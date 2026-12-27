package it.polito.wa2.group8.sales.controllers.dto

import com.fasterxml.jackson.annotation.JsonInclude
import it.polito.wa2.group8.sales.domain.CustomerContact
import it.polito.wa2.group8.sales.domain.OrderCreationLine
import it.polito.wa2.group8.sales.domain.OrderDetails
import it.polito.wa2.group8.sales.domain.OrderPrice
import it.polito.wa2.group8.sales.domain.OrderStatus
import java.time.OffsetDateTime
import java.util.UUID

enum class OrderResponseStatus { PENDING_PAYMENT, PAID, FAILED, EXPIRED, CANCELLED }

data class OrderResponse(
    val orderId: UUID,
    val eventId: UUID,
    val sessionId: UUID,
    val status: OrderResponseStatus,
    val customerContact: CustomerContact?,
    val lines: List<OrderCreationLine>,
    val total: OrderPrice,
    val createdAt: OffsetDateTime,
    val paymentStartDeadline: OffsetDateTime,
    // Sales currently stores only payment references, without a Payments snapshot.
    @get:JsonInclude(JsonInclude.Include.ALWAYS)
    val payment: Nothing? = null
)

fun OrderDetails.toResponse() = OrderResponse(
    orderId = orderId,
    eventId = eventId,
    sessionId = sessionId,
    status = when (status) {
        OrderStatus.PENDING_PAYMENT -> OrderResponseStatus.PENDING_PAYMENT
        OrderStatus.PAID -> OrderResponseStatus.PAID
        OrderStatus.PAYMENT_FAILED -> OrderResponseStatus.FAILED
        OrderStatus.EXPIRED -> OrderResponseStatus.EXPIRED
        OrderStatus.CANCELLED -> OrderResponseStatus.CANCELLED
    },
    customerContact = customerContact,
    lines = lines,
    total = total,
    createdAt = createdAt,
    paymentStartDeadline = paymentStartDeadline
)
