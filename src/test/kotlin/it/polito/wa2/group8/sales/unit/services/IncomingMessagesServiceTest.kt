package it.polito.wa2.group8.sales.unit.services

import it.polito.wa2.group8.sales.domain.messages.incoming.IMPaymentSucceeded
import it.polito.wa2.group8.sales.messaging.constant.MessageTypes
import it.polito.wa2.group8.sales.repositories.IncomingMessagesRepoI
import it.polito.wa2.group8.sales.services.impl.IncomingMessagesService
import it.polito.wa2.group8.sales.unit.TestFixtures.paymentSucceededEvent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import java.time.OffsetDateTime
import tools.jackson.databind.json.JsonMapper

class IncomingMessagesServiceTest {

    private val repo = mock(IncomingMessagesRepoI::class.java)
    private val jsonMapper = mock(JsonMapper::class.java)
    private val service = IncomingMessagesService(repo, jsonMapper)

    @Test
    fun `insertIfAbsent returns true when the row is inserted`() {
        val event = paymentSucceededEvent()
        val message = IMPaymentSucceeded(
            externalMessageId = event.eventId,
            messageType = event.type,
            payload = event.payload,
            processedAt = OffsetDateTime.now(),
        )
        `when`(jsonMapper.writeValueAsString(any())).thenReturn("""{"orderId":"order"}""")
        `when`(
            repo.insertIfAbsent(
                any<java.util.UUID>(),
                any<String>(),
                any<String>(),
                any<OffsetDateTime>(),
            )
        ).thenReturn(1)

        assertTrue(service.insertIfAbsent(message))

        val timeCaptor = argumentCaptor<OffsetDateTime>()
        verify(repo).insertIfAbsent(
            eq(event.eventId.value),
            eq(MessageTypes.PAYMENT_SUCCESS.name),
            eq("""{"orderId":"order"}"""),
            timeCaptor.capture(),
        )
        assertEquals(message.processedAt, timeCaptor.firstValue)
    }

    @Test
    fun `insertIfAbsent returns false when the message is a duplicate`() {
        val event = paymentSucceededEvent()
        val message = IMPaymentSucceeded(
            externalMessageId = event.eventId,
            messageType = event.type,
            payload = event.payload,
            processedAt = OffsetDateTime.now(),
        )
        `when`(jsonMapper.writeValueAsString(any())).thenReturn("{}")
        `when`(
            repo.insertIfAbsent(
                any<java.util.UUID>(),
                any<String>(),
                any<String>(),
                any<OffsetDateTime>(),
            )
        ).thenReturn(0)

        assertFalse(service.insertIfAbsent(message))
        verify(repo).insertIfAbsent(
            event.eventId.value,
            MessageTypes.PAYMENT_SUCCESS.name,
            "{}",
            message.processedAt,
        )
    }
}
