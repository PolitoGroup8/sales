package it.polito.wa2.group8.sales.repository

import it.polito.wa2.group8.sales.RepositoryTestBase
import it.polito.wa2.group8.sales.repositories.OrderItemsRepoI
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import java.sql.Timestamp
import java.time.OffsetDateTime
import java.util.UUID

class OrderItemsRepositoryTest : RepositoryTestBase() {

    @Autowired
    lateinit var repo: OrderItemsRepoI

    @Autowired
    lateinit var jdbc: JdbcTemplate

    @Test
    fun `findAllWithSeatByOrderId loads items with their seats`() {
        val sessionId = UUID.randomUUID()
        val seatId = UUID.randomUUID()
        val orderId = UUID.randomUUID()
        insertSession(sessionId)
        insertSeat(seatId, sessionId)
        insertOrder(orderId, sessionId)
        jdbc.update(
            """
                INSERT INTO order_items (id, sales_order_id, sales_seat_id, sales_seat_label, sales_unit_price, sales_currency)
                VALUES (?, ?, ?, ?, ?, ?)
            """.trimIndent(),
            UUID.randomUUID(),
            orderId,
            seatId,
            "A2",
            "50.00",
            "EUR",
        )

        val items = repo.findAllWithSeatByOrderId(orderId)

        assertEquals(1, items.size)
        assertEquals("A2", items[0].salesSeatLabel)
        assertEquals(seatId, items[0].seat.id)
        assertEquals("A2", items[0].seat.catalogSeatLabel)
        assertEquals("HELD", items[0].seat.status)
    }

    @Test
    fun `findAllWithSeatByOrderId returns an empty list for a missing order`() {
        assertTrue(repo.findAllWithSeatByOrderId(UUID.randomUUID()).isEmpty())
    }

    private fun insertSession(sessionId: UUID) {
        val now = OffsetDateTime.now()
        val sessionStart = Timestamp.from(now.plusHours(1).toInstant())
        val salesStart = Timestamp.from(now.minusHours(1).toInstant())
        val salesEnd = Timestamp.from(now.toInstant())
        jdbc.update(
            """
                INSERT INTO sales_sessions (
                    id, catalog_event_id, catalog_session_id, catalog_venue_id, catalog_event_name,
                    catalog_session_start_at, catalog_sales_start_at, catalog_sales_end_at,
                    catalog_max_tickets_per_order, catalog_venue_name, catalog_venue_city, snapshot_version
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
            sessionId,
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            "Concert",
            sessionStart,
            salesStart,
            salesEnd,
            4,
            "Teatro",
            "Torino",
            1,
        )
    }

    private fun insertSeat(seatId: UUID, sessionId: UUID) {
        jdbc.update(
            """
                INSERT INTO session_seats (
                    id, sales_session_id, catalog_sector_id, catalog_seat_id, catalog_seat_label,
                    catalog_sector_name, status, catalog_price, catalog_currency
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
            seatId,
            sessionId,
            UUID.randomUUID(),
            UUID.randomUUID(),
            "A2",
            "Platea",
            "HELD",
            "50.00",
            "EUR",
        )
    }

    private fun insertOrder(orderId: UUID, sessionId: UUID) {
        val now = Timestamp.from(OffsetDateTime.now().toInstant())
        jdbc.update(
            """
                INSERT INTO orders (
                    id, sales_session_id, customer_id, total_amount, currency, status, expires_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
            orderId,
            sessionId,
            UUID.randomUUID(),
            "50.00",
            "EUR",
            "PENDING_PAYMENT",
            now,
        )
    }
}
