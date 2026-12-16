package it.polito.wa2.group8.sales

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import java.util.UUID

abstract class HoldIntegrationTestBase : IntegrationTestBase() {

    @Autowired
    protected lateinit var jdbc: JdbcTemplate

    protected val sessionId = UUID.randomUUID()
    protected val catalogSessionId = UUID.randomUUID()
    protected val catalogSeatId = UUID.randomUUID()

    @BeforeEach
    fun prepareDatabase() {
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
                    DELETE FROM order_idempotency_keys
                    WHERE order_id IN (
                    SELECT id FROM orders
                   WHERE sales_session_id = ?
                )
                """.trimIndent(),
            sessionId
        )

        jdbc.update(
            """
                DELETE FROM order_items
                WHERE sales_order_id IN (
                SELECT id FROM orders
                WHERE sales_session_id = ?
                )
                """.trimIndent(),
            sessionId
        )

        jdbc.update(
            "DELETE FROM orders WHERE sales_session_id = ?",
            sessionId
        )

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

    protected fun insertSeat(label: String): UUID {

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

}