package it.polito.wa2.group8.sales.unit.messaging

import it.polito.wa2.group8.sales.exceptions.OrderDataAnomalyException
import it.polito.wa2.group8.sales.messaging.consumer.PaymentsEventConsumer
import it.polito.wa2.group8.sales.messaging.domain.PaymentSucceededEvent
import it.polito.wa2.group8.sales.messaging.dto.UnknownEventDTO
import it.polito.wa2.group8.sales.messaging.service.PaymentsEventHandlerI
import it.polito.wa2.group8.sales.unit.TestFixtures.ORDER_ID
import it.polito.wa2.group8.sales.unit.TestFixtures.paymentSucceededEventDto
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.any
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.amqp.AmqpRejectAndDontRequeueException

class PaymentsEventConsumerTest {

    private val handler = mock(PaymentsEventHandlerI::class.java)
    private val consumer = PaymentsEventConsumer(handler)

    @Test
    fun `PAYMENT_SUCCESS event is converted and forwarded to the handler`() {
        val dto = paymentSucceededEventDto()

        consumer.consume(dto)

        val captor = argumentCaptor<PaymentSucceededEvent>()
        verify(handler).handlePaymentSuccess(captor.capture())
        val event = captor.firstValue
        assertEquals(dto.eventId, event.eventId.value.toString())
        assertEquals(ORDER_ID, event.payload.orderId.value)
        assertEquals("50.00", event.payload.amount.amount.value)
    }

    @Test
    fun `unknown event is ignored`() {
        consumer.consume(UnknownEventDTO(eventId = "unknown-1", type = "ORDER_CREATED"))

        verifyNoInteractions(handler)
    }

    @Test
    fun `data anomaly is not requeued`() {
        val dto = paymentSucceededEventDto()
        doThrow(OrderDataAnomalyException(ORDER_ID, "Seats not in HELD status"))
            .`when`(handler).handlePaymentSuccess(any<PaymentSucceededEvent>())

        assertThrows(AmqpRejectAndDontRequeueException::class.java) { consumer.consume(dto) }
    }
}
