package it.polito.wa2.group8.sales.domain

import java.time.OffsetDateTime
import java.util.UUID

data class OrderPage(
    val items: List<OrderDetails>,
    val nextCursor: UUID?,
    val limit: Int
)

data class OrderDetails(
    val orderId: UUID,
    val eventId: UUID,
    val sessionId: UUID,
    val status: OrderStatus,
    val customerContact: CustomerContact?,
    val lines: List<OrderCreationLine>,
    val total: OrderPrice,
    val createdAt: OffsetDateTime,
    val paymentStartDeadline: OffsetDateTime
)
