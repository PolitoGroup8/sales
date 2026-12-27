package it.polito.wa2.group8.sales.messaging.dto

data class PaymentFailedEventDTO(
    override val type: String,
    override val message: String,
    override val eventId: String,
    override val occurredAt: String,
    val payload: PaymentFailedDTO,
    override val correlationId: String? = null,
) : RabbitEventDTO

data class PaymentFailedDTO(
    val orderId: String,
    val paymentId: String,
    val reason: String? = null,
)
