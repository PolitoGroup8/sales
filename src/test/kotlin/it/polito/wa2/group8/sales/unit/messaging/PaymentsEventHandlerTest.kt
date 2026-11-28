package it.polito.wa2.group8.sales.unit.messaging

import it.polito.wa2.group8.sales.domain.messages.incoming.IMPaymentSucceeded
import it.polito.wa2.group8.sales.messaging.service.impl.PaymentsEventHandler
import it.polito.wa2.group8.sales.services.IncomingMessagesServiceI
import it.polito.wa2.group8.sales.services.OrderServiceI
import it.polito.wa2.group8.sales.unit.TestFixtures.paymentSucceededEvent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.any
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import java.time.Duration
import java.time.OffsetDateTime

class PaymentsEventHandlerTest {

    private val orderService = mock(OrderServiceI::class.java)
    private val incomingMessagesService = mock(IncomingMessagesServiceI::class.java)
    private val handler = PaymentsEventHandler(orderService, incomingMessagesService)

    @Test
    fun `new event is stored in the inbox and forwarded to OrderService`() {
        val event = paymentSucceededEvent()
        `when`(incomingMessagesService.insertIfAbsent(any<IMPaymentSucceeded>())).thenReturn(true)

        handler.handlePaymentSuccess(event)

        val captor = argumentCaptor<IMPaymentSucceeded>()
        verify(incomingMessagesService).insertIfAbsent(captor.capture())
        val saved = captor.firstValue
        assertEquals(event.eventId, saved.externalMessageId)
        assertEquals(event.type, saved.messageType)
        assertEquals(event.payload, saved.payload)
        assertTrue(Duration.between(saved.processedAt, OffsetDateTime.now()).abs().seconds < 5)

        verify(orderService).holdPaymentSucceeded(event.payload)
    }

    @Test
    fun `duplicate event is ignored and OrderService is not called`() {
        val event = paymentSucceededEvent()
        `when`(incomingMessagesService.insertIfAbsent(any<IMPaymentSucceeded>())).thenReturn(false)

        handler.handlePaymentSuccess(event)

        verify(incomingMessagesService).insertIfAbsent(any<IMPaymentSucceeded>())
        verifyNoInteractions(orderService)
    }
}
