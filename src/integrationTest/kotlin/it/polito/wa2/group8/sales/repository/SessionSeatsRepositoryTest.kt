package it.polito.wa2.group8.sales.repository

import it.polito.wa2.group8.sales.IntegrationTestBase
import it.polito.wa2.group8.sales.repositories.SessionSeatsRepoI
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.support.TransactionTemplate
import java.sql.SQLException
import java.util.UUID
import javax.sql.DataSource

class SessionSeatsRepositoryTest : IntegrationTestBase() {

    @Autowired
    lateinit var repo: SessionSeatsRepoI

    @Autowired
    lateinit var jdbc: JdbcTemplate

    @Autowired
    lateinit var transaction: TransactionTemplate

    @Autowired
    lateinit var dataSource: DataSource

    private fun insertSession(sessionId: UUID) {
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

    private fun insertSeat(
        sessionId: UUID,
        catalogSeatId: UUID
    ) {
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

    private fun tryLockSeat(
        sessionId: UUID,
        catalogSeatId: UUID
    ) {
        dataSource.connection.use { connection ->
            connection.autoCommit = true

            connection.prepareStatement(
                """
            SELECT id
            FROM session_seats
            WHERE sales_session_id = ?
              AND catalog_seat_id = ?
            FOR UPDATE NOWAIT
            """.trimIndent()
            ).use { statement ->

                statement.setObject(1, sessionId)
                statement.setObject(2, catalogSeatId)

                statement.executeQuery().use { result ->
                    check(result.next()) { "Seat not found" }
                }
            }
        }
    }

    @Test
    fun `seat remains locked until transaction commits`() {

        val sessionId = UUID.randomUUID()
        val catalogSeatId = UUID.randomUUID()

        try {
            insertSession(sessionId)
            insertSeat(sessionId, catalogSeatId)

            transaction.executeWithoutResult {

                val seats = repo.findSeatsForUpdate(
                    sessionId,
                    listOf(catalogSeatId)
                )

                assertEquals(1, seats.size)
                assertEquals("FREE", seats.first().status)

                val exception = assertThrows(
                    SQLException::class.java
                ) {
                    tryLockSeat(sessionId, catalogSeatId)
                }

                assertEquals("55P03", exception.sqlState)
            }

            tryLockSeat(sessionId, catalogSeatId)

        } finally {
            jdbc.update(
                "DELETE FROM session_seats WHERE sales_session_id = ?",
                sessionId
            )

            jdbc.update(
                "DELETE FROM sales_sessions WHERE id = ?",
                sessionId
            )
        }
    }
}