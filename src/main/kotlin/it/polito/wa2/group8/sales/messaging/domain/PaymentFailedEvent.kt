package it.polito.wa2.group8.sales.messaging.domain

import it.polito.wa2.group8.sales.domain.types.EntityId
import it.polito.wa2.group8.sales.messaging.constant.MessageTypes
import kotlin.time.Instant

data class PaymentFailedEvent(
    override val eventId: EntityId,
    override val occurredAt: Instant,
    override val message: String,
    override val type: MessageTypes,
    val payload: PaymentFailed
) : RabbitEvent

/** A definitive failure: the payment can no longer succeed. A declined card or a timeout is not one. */
data class PaymentFailed(
    val orderId: EntityId,
    val paymentId: EntityId,
    val reason: String?
)
