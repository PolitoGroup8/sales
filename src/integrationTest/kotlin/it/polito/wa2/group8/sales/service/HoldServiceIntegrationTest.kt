package it.polito.wa2.group8.sales.service

import it.polito.wa2.group8.sales.IntegrationTestBase
import it.polito.wa2.group8.sales.domain.HoldStatus
import it.polito.wa2.group8.sales.exceptions.SeatsUnavailableException
import it.polito.wa2.group8.sales.repositories.HoldItemRepoI
import it.polito.wa2.group8.sales.repositories.HoldRepoI
import it.polito.wa2.group8.sales.services.HoldServiceI
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Duration
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import it.polito.wa2.group8.sales.exceptions.InvalidSeatSelectionException
import it.polito.wa2.group8.sales.exceptions.MaxSeatsExceededException
import it.polito.wa2.group8.sales.exceptions.SalesNotOpenException
import it.polito.wa2.group8.sales.exceptions.SessionNotFoundException
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.springframework.dao.DataIntegrityViolationException
import java.sql.SQLException

class HoldServiceIntegrationTest : IntegrationTestBase() {

    @Autowired
    lateinit var holdService: HoldServiceI

    @Autowired
    lateinit var holdRepo: HoldRepoI

    @Autowired
    lateinit var holdItemRepo: HoldItemRepoI

    @Autowired
    lateinit var jdbc: JdbcTemplate

    private val sessionId = UUID.randomUUID()
    private val catalogSessionId = UUID.randomUUID()
    private val catalogSeatId = UUID.randomUUID()

    @BeforeEach
    fun setUp() {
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
            ?,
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
            sessionId,
            catalogSessionId
        )

        jdbc.update(
            """
        INSERT INTO session_seats (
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
            gen_random_uuid(),
            ?,
            'A1',
            'Platea',
            'FREE',
            '50.00',
            'EUR'
        )
        """.trimIndent(),
            sessionId,
            catalogSeatId
        )
    }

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

    private fun verifyHold(
        holdId: UUID,
        customerId: UUID
    ) {
        val hold = holdRepo.findById(holdId).orElseThrow()

        assertEquals(customerId, hold.customerId)
        assertEquals(HoldStatus.ACTIVE, hold.status)
        assertEquals("50.00", hold.totalAmount)
        assertEquals("EUR", hold.currency)

        assertEquals(
            Duration.ofMinutes(10),
            Duration.between(hold.createdAt, hold.expiresAt)
        )

        val items = holdItemRepo.findAllByHoldId(holdId)

        assertEquals(1, items.size)
        assertEquals("50.00", items.single().unitPrice)

        val holdCount = jdbc.queryForObject(
            """
        SELECT COUNT(*)
        FROM holds
        WHERE sales_session_id = ?
        """.trimIndent(),
            Long::class.java,
            sessionId
        )

        assertEquals(1L, holdCount)

        val seatStatus = jdbc.queryForObject(
            """
        SELECT s.status
        FROM session_seats s
        JOIN hold_items i ON i.sales_seat_id = s.id
        WHERE s.sales_session_id = ?
          AND s.catalog_seat_id = ?
          AND i.hold_id = ?
        """.trimIndent(),
            String::class.java,
            sessionId,
            catalogSeatId,
            holdId
        )

        assertEquals("HELD", seatStatus)
    }

    private fun insertSeat(label: String): UUID {

        val seatId = UUID.randomUUID()

        jdbc.update(
            """
        INSERT INTO session_seats (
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
            gen_random_uuid(),
            ?,
            ?,
            'Platea',
            'FREE',
            '50.00',
            'EUR'
        )
        """.trimIndent(),
            sessionId,
            seatId,
            label
        )

        return seatId
    }

    private fun seatStatus(seatId: UUID): String =
        jdbc.queryForObject(
            """
        SELECT status
        FROM session_seats
        WHERE sales_session_id = ?
          AND catalog_seat_id = ?
        """.trimIndent(),
            String::class.java,
            sessionId,
            seatId
        )!!

    private fun countHolds(): Long =
        jdbc.queryForObject(
            """
        SELECT COUNT(*)
        FROM holds
        WHERE sales_session_id = ?
        """.trimIndent(),
            Long::class.java,
            sessionId
        )!!

    private fun countHoldItems(): Long =
        jdbc.queryForObject(
            """
        SELECT COUNT(*)
        FROM hold_items i
        JOIN session_seats s
            ON s.id = i.sales_seat_id
        WHERE s.sales_session_id = ?
        """.trimIndent(),
            Long::class.java,
            sessionId
        )!!

    private fun verifyNoHoldCreated() {
        assertEquals(0L, countHolds())
        assertEquals(0L, countHoldItems())
        assertEquals("FREE", seatStatus(catalogSeatId))
    }

    @Test
    fun `customer creates a hold for a free seat`() {

        val customerId = UUID.randomUUID()

        val holdId = holdService.createHold(
            sessionId = catalogSessionId,
            customerId = customerId,
            seatIds = listOf(catalogSeatId)
        )

        verifyHold(holdId, customerId)
    }

    private fun concurrentHoldAttempts(
        customers: Int
    ) {
        val executor = Executors.newFixedThreadPool(customers)
        val barrier = CyclicBarrier(customers)

        try {
            val tasks = List(customers) {

                Callable<Pair<UUID, UUID>?> {

                    val customerId = UUID.randomUUID()

                    barrier.await(10, TimeUnit.SECONDS)

                    try {
                        val holdId = holdService.createHold(
                            sessionId = catalogSessionId,
                            customerId = customerId,
                            seatIds = listOf(catalogSeatId)
                        )

                        customerId to holdId

                    } catch (ex: SeatsUnavailableException) {

                        assertEquals(
                            listOf(catalogSeatId),
                            ex.seatIds
                        )

                        null
                    }
                }
            }

            val results = executor.invokeAll(
                tasks,
                30,
                TimeUnit.SECONDS
            ).map { it.get() }

            val successful = results.filterNotNull()
            val rejected = results.count { it == null }

            assertEquals(1, successful.size)
            assertEquals(customers - 1, rejected)

            val (customerId, holdId) = successful.single()

            verifyHold(holdId, customerId)

        } finally {
            executor.shutdownNow()
            check(executor.awaitTermination(10, TimeUnit.SECONDS))
        }
    }

    @Test
    fun `only one of two customers reserves the same seat`() {
        concurrentHoldAttempts(2)
    }

    @Test
    fun `only one of fifty customers reserves the same seat`() {
        concurrentHoldAttempts(50)
    }

    @Test
    fun `overlapping carts reserve all requested seats or none`() {

        val a1 = catalogSeatId
        val a2 = insertSeat("A2")
        val a3 = insertSeat("A3")

        val anna = UUID.randomUUID()
        val luca = UUID.randomUUID()

        val carts = mapOf(
            anna to listOf(a1, a2),
            luca to listOf(a2, a3)
        )

        val executor = Executors.newFixedThreadPool(2)
        val barrier = CyclicBarrier(2)

        try {
            val tasks = carts.map { (customerId, seats) ->

                Callable<Pair<UUID, UUID>?> {

                    barrier.await(10, TimeUnit.SECONDS)

                    try {
                        val holdId = holdService.createHold(
                            catalogSessionId,
                            customerId,
                            seats
                        )

                        customerId to holdId

                    } catch (ex: SeatsUnavailableException) {

                        assertEquals(listOf(a2), ex.seatIds)

                        null
                    }
                }
            }

            val results = executor.invokeAll(
                tasks,
                30,
                TimeUnit.SECONDS
            ).map { it.get() }

            val successful = results.filterNotNull()

            assertEquals(1, successful.size)

            val (winner, holdId) = successful.single()

            val hold = holdRepo.findById(holdId).orElseThrow()

            assertEquals(winner, hold.customerId)
            assertEquals(HoldStatus.ACTIVE, hold.status)
            assertEquals("100.00", hold.totalAmount)

            assertEquals(1L, countHolds())
            assertEquals(2L, countHoldItems())

            val expectedSeats = carts.getValue(winner)

            val actualSeats = jdbc.queryForList(
                """
            SELECT s.catalog_seat_id
            FROM hold_items i
            JOIN session_seats s
                ON s.id = i.sales_seat_id
            WHERE i.hold_id = ?
            """.trimIndent(),
                UUID::class.java,
                holdId
            )

            assertEquals(
                expectedSeats.toSet(),
                actualSeats.toSet()
            )

            listOf(a1, a2, a3).forEach { seatId ->

                val expectedStatus =
                    if (seatId in expectedSeats) "HELD"
                    else "FREE"

                assertEquals(
                    expectedStatus,
                    seatStatus(seatId)
                )
            }

        } finally {
            executor.shutdownNow()
            check(executor.awaitTermination(10, TimeUnit.SECONDS))
        }
    }

    @Test
    fun `failure during seat update rolls back the entire hold`() {

        val customerId = UUID.randomUUID()

        val constraintName =
            "test_rollback_${sessionId.toString().replace("-", "")}"

        jdbc.execute(
            """
        ALTER TABLE session_seats
        ADD CONSTRAINT $constraintName
        CHECK (
            sales_session_id != '$sessionId'
            OR status != 'HELD'
        )
        """.trimIndent()
        )

        try {
            val exception = assertThrows(
                DataIntegrityViolationException::class.java
            ) {
                holdService.createHold(
                    catalogSessionId,
                    customerId,
                    listOf(catalogSeatId)
                )
            }

            val sqlException = generateSequence<Throwable>(
                exception
            ) { it.cause }
                .filterIsInstance<SQLException>()
                .first()

            assertEquals("23514", sqlException.sqlState)

            assertTrue(
                sqlException.message.orEmpty()
                    .contains(constraintName)
            )

            assertEquals(0L, countHolds())
            assertEquals(0L, countHoldItems())
            assertEquals("FREE", seatStatus(catalogSeatId))

        } finally {
            jdbc.execute(
                """
            ALTER TABLE session_seats
            DROP CONSTRAINT $constraintName
            """.trimIndent()
            )
        }
    }

    @Test
    fun `unknown session is rejected`() {

        val unknownSession = UUID.randomUUID()

        val exception = assertThrows(
            SessionNotFoundException::class.java
        ) {
            holdService.createHold(
                unknownSession,
                UUID.randomUUID(),
                listOf(catalogSeatId)
            )
        }

        assertEquals(unknownSession, exception.sessionId)

        verifyNoHoldCreated()
    }

    @Test
    fun `sales not yet open are rejected`() {

        jdbc.update(
            """
        UPDATE sales_sessions
        SET catalog_sales_start_at =
            NOW() + INTERVAL '1 hour'
        WHERE id = ?
        """.trimIndent(),
            sessionId
        )

        assertThrows(SalesNotOpenException::class.java) {
            holdService.createHold(
                catalogSessionId,
                UUID.randomUUID(),
                listOf(catalogSeatId)
            )
        }

        verifyNoHoldCreated()
    }

    @Test
    fun `closed sales are rejected`() {

        jdbc.update(
            """
        UPDATE sales_sessions
        SET catalog_sales_end_at =
            NOW() - INTERVAL '1 hour'
        WHERE id = ?
        """.trimIndent(),
            sessionId
        )

        assertThrows(SalesNotOpenException::class.java) {
            holdService.createHold(
                catalogSessionId,
                UUID.randomUUID(),
                listOf(catalogSeatId)
            )
        }

        verifyNoHoldCreated()
    }

    @Test
    fun `empty seat selection is rejected`() {

        assertThrows(InvalidSeatSelectionException::class.java) {
            holdService.createHold(
                catalogSessionId,
                UUID.randomUUID(),
                emptyList()
            )
        }

        verifyNoHoldCreated()
    }

    @Test
    fun `duplicate seats are rejected`() {

        assertThrows(InvalidSeatSelectionException::class.java) {
            holdService.createHold(
                catalogSessionId,
                UUID.randomUUID(),
                listOf(catalogSeatId, catalogSeatId)
            )
        }

        verifyNoHoldCreated()
    }

    @Test
    fun `unknown seat is rejected`() {

        val unknownSeat = UUID.randomUUID()

        assertThrows(InvalidSeatSelectionException::class.java) {
            holdService.createHold(
                catalogSessionId,
                UUID.randomUUID(),
                listOf(catalogSeatId, unknownSeat)
            )
        }

        verifyNoHoldCreated()
    }

    @Test
    fun `purchase limit cannot be exceeded`() {

        val seats = listOf(
            catalogSeatId,
            insertSeat("A2"),
            insertSeat("A3"),
            insertSeat("A4"),
            insertSeat("A5")
        )

        val exception = assertThrows(
            MaxSeatsExceededException::class.java
        ) {
            holdService.createHold(
                catalogSessionId,
                UUID.randomUUID(),
                seats
            )
        }

        assertEquals(5, exception.requested)
        assertEquals(4, exception.maximum)

        verifyNoHoldCreated()

        seats.forEach {
            assertEquals("FREE", seatStatus(it))
        }
    }

    @Test
    fun `sold seat prevents the entire reservation`() {

        val soldSeat = insertSeat("A2")

        jdbc.update(
            """
        UPDATE session_seats
        SET status = 'SOLD'
        WHERE sales_session_id = ?
          AND catalog_seat_id = ?
        """.trimIndent(),
            sessionId,
            soldSeat
        )

        val exception = assertThrows(
            SeatsUnavailableException::class.java
        ) {
            holdService.createHold(
                catalogSessionId,
                UUID.randomUUID(),
                listOf(catalogSeatId, soldSeat)
            )
        }

        assertEquals(listOf(soldSeat), exception.seatIds)

        verifyNoHoldCreated()

        assertEquals("SOLD", seatStatus(soldSeat))
    }
}