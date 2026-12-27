package it.polito.wa2.group8.sales.controllers.dto

import com.fasterxml.jackson.annotation.JsonInclude
import it.polito.wa2.group8.sales.domain.CustomerContact
import it.polito.wa2.group8.sales.domain.OrderCreationLine
import it.polito.wa2.group8.sales.domain.OrderDetails
import it.polito.wa2.group8.sales.domain.OrderPage
import it.polito.wa2.group8.sales.domain.OrderPayment
import it.polito.wa2.group8.sales.domain.OrderPrice
import it.polito.wa2.group8.sales.domain.OrderStatus
import it.polito.wa2.group8.sales.domain.PaymentStatus
import java.time.OffsetDateTime
import java.util.UUID

enum class OrderResponseStatus { PENDING_PAYMENT, PAID, FAILED, EXPIRED, CANCELLED }

data class OrderPageResponse(
    val items: List<OrderResponse>,
    @get:JsonInclude(JsonInclude.Include.ALWAYS)
    val nextCursor: UUID?,
    val limit: Int
)

fun OrderPage.toResponse() = OrderPageResponse(items.map { it.toResponse() }, nextCursor, limit)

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
    // Present only when starting the payment: Sales stores its reference, not a snapshot.
    @get:JsonInclude(JsonInclude.Include.ALWAYS)
    val payment: PaymentResponse? = null
)

data class PaymentResponse(
    val paymentId: UUID,
    val status: PaymentStatus,
    @get:JsonInclude(JsonInclude.Include.ALWAYS)
    val paymentUrl: String?,
    val paymentDeadline: OffsetDateTime
)

fun OrderDetails.toResponse(payment: OrderPayment? = null) = OrderResponse(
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
    paymentStartDeadline = paymentStartDeadline,
    payment = payment?.let { PaymentResponse(it.paymentId, it.status, it.paymentUrl, it.paymentDeadline) }
)
