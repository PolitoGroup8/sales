package it.polito.wa2.group8.sales.domain

import java.time.OffsetDateTime
import java.util.UUID

enum class PaymentStatus { CREATED, PENDING, UNCERTAIN, SUCCEEDED, FAILED }

/** The payment as Payments describes it: Sales stores only its ID. */
data class OrderPayment(
    val paymentId: UUID,
    val status: PaymentStatus,
    val paymentUrl: String?,
    val paymentDeadline: OffsetDateTime
) {
    /** False while the customer can neither pay nor know the outcome. */
    val isReady: Boolean
        get() = paymentUrl != null || status == PaymentStatus.SUCCEEDED || status == PaymentStatus.FAILED
}

/** [payment] is null when Payments did not confirm: the request may be repeated. */
data class OrderPaymentStart(
    val order: OrderDetails,
    val payment: OrderPayment?
)
