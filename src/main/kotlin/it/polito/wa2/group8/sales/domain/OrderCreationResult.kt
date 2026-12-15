package it.polito.wa2.group8.sales.domain

import com.fasterxml.jackson.annotation.JsonInclude
import java.time.OffsetDateTime
import java.util.UUID

data class OrderCreationResult(
    val orderId: UUID,
    val eventId: UUID,
    val sessionId: UUID,
    val status: OrderStatus,
    val customerContact: CustomerContact,
    val lines: List<OrderCreationLine>,
    val total: OrderPrice,
    val createdAt: OffsetDateTime,
    val paymentStartDeadline: OffsetDateTime,

    @get:JsonInclude(JsonInclude.Include.ALWAYS)
    val payment: Nothing? = null
)

data class OrderCreationLine(
    val orderLineId: UUID,
    val seatId: UUID,
    val label: String,
    val sectorId: UUID,
    val sector: String,
    val price: OrderPrice
)

data class OrderPrice(
    val amount: String,
    val currency: String
)