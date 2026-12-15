package it.polito.wa2.group8.sales.service

import it.polito.wa2.group8.sales.IntegrationTestBase
import it.polito.wa2.group8.sales.services.impl.HoldExpirationService
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import java.util.UUID

class HoldExpirationServiceIntegrationTest : IntegrationTestBase() {

    @Autowired
    lateinit var expirationService: HoldExpirationService

    @Autowired
    lateinit var jdbc: JdbcTemplate

    @Autowired
    lateinit var transactionManager: PlatformTransactionManager

    @Autowired
    lateinit var entityManager: EntityManager

    private val sessionId = UUID.randomUUID()

    private lateinit var transaction: TransactionTemplate

    private data class TestHold(
        val holdId: UUID,
        val seatId: UUID
    )

    @BeforeEach
    fun setUp() {

        transaction = TransactionTemplate(transactionManager).apply {
            propagationBehavior =
                TransactionDefinition.PROPAGATION_REQUIRES_NEW
        }

        jdbc.update(
            """
        INSERT INTO sales_sessions (
            id,
            catalog_event_id,
            catalog_session_id,
            catalog_venue_id,
            catalog_event_name,
            catalog_session_start_at,
            catalog_sales_start_at,
            catalog_sales_end_at,
            catalog_max_tickets_per_order,
            catalog_venue_name,
            catalog_venue_city,
            snapshot_version
        ) VALUES (
            ?,
            gen_random_uuid(),
            gen_random_uuid(),
            gen_random_uuid(),
            'Concert',
            NOW() + INTERVAL '2 days',
            NOW() - INTERVAL '1 day',
            NOW() + INTERVAL '1 day',
            4,
            'Teatro',
            'Torino',
            1
        )
        """.trimIndent(),
            sessionId
        )
    }

    // questo metodo c'è anche in HoldServiceIntegrationTest ma l'ho ricopiato per evitare coupling
    @AfterEach
    fun cleanUp() {
        jdbc.update(
            """
        DELETE FROM hold_items
        WHERE hold_id IN (
            SELECT id FROM holds
            WHERE sales_session_id = ?
        )
        """.trimIndent(),
            sessionId
        )

        jdbc.update(
            "DELETE FROM holds WHERE sales_session_id = ?",
            sessionId
        )

        jdbc.update(
            "DELETE FROM session_seats WHERE sales_session_id = ?",
            sessionId
        )

        jdbc.update(
            "DELETE FROM sales_sessions WHERE id = ?",
            sessionId
        )
    }

    private fun insertHold(
        expired: Boolean = true,
        status: String = "ACTIVE"
    ): TestHold {

        val holdId = UUID.randomUUID()
        val seatId = UUID.randomUUID()

        val expirationMinutes = if (expired) -5 else 10

        jdbc.update(
            """
        INSERT INTO session_seats (
            id,
            sales_session_id,
            catalog_sector_id,
            catalog_seat_id,
            catalog_seat_label,
            catalog_sector_name,
            status,
            catalog_price,
            catalog_currency
        ) VALUES (
            ?,
            ?,
            gen_random_uuid(),
            gen_random_uuid(),
            'A1',
            'Platea',
            'HELD',
            '50.00',
            'EUR'
        )
        """.trimIndent(),
            seatId,
            sessionId
        )

        jdbc.update(
            """
        INSERT INTO holds (
            id,
            sales_session_id,
            customer_id,
            total_amount,
            currency,
            status,
            created_at,
            expires_at
        ) VALUES (
            ?,
            ?,
            gen_random_uuid(),
            '50.00',
            'EUR',
            ?,
            NOW() + (? * INTERVAL '1 minute'),
            NOW() + (? * INTERVAL '1 minute')
        )
        """.trimIndent(),
            holdId,
            sessionId,
            status,
            expirationMinutes - 10,
            expirationMinutes
        )

        jdbc.update(
            """
        INSERT INTO hold_items (
            hold_id,
            sales_seat_id,
            unit_price
        ) VALUES (?, ?, '50.00')
        """.trimIndent(),
            holdId,
            seatId
        )

        return TestHold(holdId, seatId)
    }

    private fun holdStatus(holdId: UUID): String =
        jdbc.queryForObject(
            "SELECT status FROM holds WHERE id = ?",
            String::class.java,
            holdId
        )!!

    private fun seatStatus(seatId: UUID): String =
        jdbc.queryForObject(
            "SELECT status FROM session_seats WHERE id = ?",
            String::class.java,
            seatId
        )!!

    private fun countByState(
        holdStatus: String,
        seatStatus: String
    ): Long =
        jdbc.queryForObject(
            """
        SELECT COUNT(*)
        FROM holds h
        JOIN hold_items i ON i.hold_id = h.id
        JOIN session_seats s ON s.id = i.sales_seat_id
        WHERE h.sales_session_id = ?
          AND h.status = ?
          AND s.status = ?
        """.trimIndent(),
            Long::class.java,
            sessionId,
            holdStatus,
            seatStatus
        )!!

    @Test
    fun `expired hold releases its seat`() {

        val hold = insertHold()

        val processed = expirationService.expireBatch()

        assertEquals(1, processed)
        assertEquals("EXPIRED", holdStatus(hold.holdId))
        assertEquals("FREE", seatStatus(hold.seatId))
    }

    @Test
    fun `active hold before expiration remains unchanged`() {

        val hold = insertHold(expired = false)

        val processed = expirationService.expireBatch()

        assertEquals(0, processed)
        assertEquals("ACTIVE", holdStatus(hold.holdId))
        assertEquals("HELD", seatStatus(hold.seatId))
    }

    @Test
    fun `converted hold keeps its seat reserved`() {

        val hold = insertHold(
            expired = true,
            status = "CONVERTED"
        )

        val processed = expirationService.expireBatch()

        assertEquals(0, processed)
        assertEquals("CONVERTED", holdStatus(hold.holdId))
        assertEquals("HELD", seatStatus(hold.seatId))
    }

    @Test
    fun `expiration is idempotent`() {

        val hold = insertHold()

        assertEquals(1, expirationService.expireBatch())
        assertEquals(0, expirationService.expireBatch())
        assertEquals(0, expirationService.expireBatch())

        assertEquals("EXPIRED", holdStatus(hold.holdId))
        assertEquals("FREE", seatStatus(hold.seatId))
    }

    @Test
    fun `skip locked processes other expired holds`() {

        val h1 = insertHold()
        val h2 = insertHold()

        transaction.executeWithoutResult {

            jdbc.queryForObject(
                """
            SELECT id
            FROM holds
            WHERE id = ?
            FOR UPDATE
            """.trimIndent(),
                UUID::class.java,
                h1.holdId
            )

            val processed = transaction.execute {

                jdbc.execute(
                    "SET LOCAL lock_timeout = '2s'"
                )

                expirationService.expireBatch()
            }

            assertEquals(1, processed)

            assertEquals("ACTIVE", holdStatus(h1.holdId))
            assertEquals("HELD", seatStatus(h1.seatId))

            assertEquals("EXPIRED", holdStatus(h2.holdId))
            assertEquals("FREE", seatStatus(h2.seatId))
        }

        assertEquals(1, expirationService.expireBatch())

        assertEquals("EXPIRED", holdStatus(h1.holdId))
        assertEquals("FREE", seatStatus(h1.seatId))
    }

    @Test
    fun `expiration processes at most one hundred holds per batch`() {

        transaction.executeWithoutResult {
            repeat(150) {
                insertHold()
            }
        }

        assertEquals(100, expirationService.expireBatch())

        assertEquals(100L, countByState("EXPIRED", "FREE"))
        assertEquals(50L, countByState("ACTIVE", "HELD"))

        assertEquals(50, expirationService.expireBatch())

        assertEquals(150L, countByState("EXPIRED", "FREE"))
        assertEquals(0L, countByState("ACTIVE", "HELD"))

        assertEquals(0, expirationService.expireBatch())
    }

    @Test
    fun `concurrent expiration workers process disjoint batches`() {

        transaction.executeWithoutResult {
            repeat(150) {
                insertHold()
            }
        }

        transaction.executeWithoutResult {

            val firstBatch = expirationService.expireBatch()

            assertEquals(100, firstBatch)

            val secondBatch = transaction.execute {

                jdbc.execute(
                    "SET LOCAL lock_timeout = '2s'"
                )

                expirationService.expireBatch()
            }

            assertEquals(50, secondBatch)
        }

        assertEquals(150L, countByState("EXPIRED", "FREE"))
        assertEquals(0L, countByState("ACTIVE", "HELD"))

        assertEquals(0, expirationService.expireBatch())
    }

    @Test
    fun `rollback restores expired holds and reserved seats`() {

        val hold = insertHold()

        transaction.executeWithoutResult { status ->

            val processed = expirationService.expireBatch()

            assertEquals(1, processed)

            entityManager.flush()

            assertEquals("EXPIRED", holdStatus(hold.holdId))
            assertEquals("FREE", seatStatus(hold.seatId))

            status.setRollbackOnly()
        }

        assertEquals("ACTIVE", holdStatus(hold.holdId))
        assertEquals("HELD", seatStatus(hold.seatId))

        assertEquals(1, expirationService.expireBatch())

        assertEquals("EXPIRED", holdStatus(hold.holdId))
        assertEquals("FREE", seatStatus(hold.seatId))
    }

}