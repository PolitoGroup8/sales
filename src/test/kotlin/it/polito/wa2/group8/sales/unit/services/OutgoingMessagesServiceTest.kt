package it.polito.wa2.group8.sales.unit.services

import it.polito.wa2.group8.sales.db.entities.OutgoingMessagesEntity
import it.polito.wa2.group8.sales.domain.messages.outgoing.IssueTicketData
import it.polito.wa2.group8.sales.domain.messages.outgoing.IssueTicketEvent
import it.polito.wa2.group8.sales.domain.messages.outgoing.IssueTicketPayload
import it.polito.wa2.group8.sales.domain.types.Email
import it.polito.wa2.group8.sales.domain.types.EntityId
import it.polito.wa2.group8.sales.messaging.constant.MessageTypes
import it.polito.wa2.group8.sales.repositories.OutgoingMessagesRepoI
import it.polito.wa2.group8.sales.services.impl.OutgoingMessagesService
import it.polito.wa2.group8.sales.unit.TestFixtures.paymentSucceededEvent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.any
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import tools.jackson.databind.ObjectMapper
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.time.OffsetDateTime
import java.util.Optional
import java.util.UUID

class OutgoingMessagesServiceTest {

    private val repo = mock(OutgoingMessagesRepoI::class.java)
    private val objectMapper = mock(ObjectMapper::class.java)
    private val service = OutgoingMessagesService(repo, objectMapper)

    @Test
    fun `recordOrderPaid saves an ORDER_PAID message with JSON payload`() {
        val occurredAt = OffsetDateTime.parse("2026-11-20T20:31:00Z")
        val payload = payload()
        `when`(objectMapper.writeValueAsString(any())).thenReturn("""{"type":"ORDER_PAID"}""")

        service.recordOrderPaid(payload, occurredAt)

        val captor = argumentCaptor<OutgoingMessagesEntity>()
        verify(repo).save(captor.capture())
        val saved = captor.firstValue
        assertEquals(MessageTypes.ORDER_PAID.name, saved.messageType)
        assertEquals("""{"type":"ORDER_PAID"}""", saved.payload)
        assertEquals(occurredAt, saved.createdAt)
        assertNull(saved.publishedAt)
    }

    @Test
    fun `the correlation id is in the stored JSON and is read back for the publisher`() {
        val service = OutgoingMessagesService(repo, jacksonObjectMapper())

        service.recordOrderPaid(payload(), OffsetDateTime.now())

        val captor = argumentCaptor<OutgoingMessagesEntity>()
        verify(repo).save(captor.capture())
        val saved = captor.firstValue.apply { id = UUID.randomUUID() }
        val json = jacksonObjectMapper().readTree(saved.payload)
        assertEquals("corr-1", json.path("correlationId").stringValue())

        // A message stored before this field existed has no id
        val old = entity(MessageTypes.ORDER_PAID.name, "{}", OffsetDateTime.now(), null)
            .apply { id = UUID.randomUUID() }
        `when`(repo.findAllByPublishedAtIsNullOrderByCreatedAtAsc()).thenReturn(listOf(saved, old))

        assertEquals(listOf("corr-1", null), service.findPendingMessages().map { it.correlationId })
    }

    @Test
    fun `findPendingMessages discards unknown types and messages without an id`() {
        val now = OffsetDateTime.now()
        val valid = entity(MessageTypes.ORDER_PAID.name, "{}", now, null).apply { id = UUID.randomUUID() }
        val unknownType = entity("NOT_A_TYPE", "{}", now, null).apply { id = UUID.randomUUID() }
        val noId = entity(MessageTypes.ORDER_PAID.name, "{}", now, null)
        `when`(repo.findAllByPublishedAtIsNullOrderByCreatedAtAsc())
            .thenReturn(listOf(valid, unknownType, noId))

        val pending = service.findPendingMessages()

        assertEquals(1, pending.size)
        assertEquals(valid.id, pending[0].id.value)
        assertEquals(MessageTypes.ORDER_PAID, pending[0].messageType)
        assertEquals("{}", pending[0].payloadJson)
    }

    @Test
    fun `markAsPublished sets publishedAt on an existing message`() {
        val entity = entity(MessageTypes.ORDER_PAID.name, "{}", OffsetDateTime.now(), null)
            .apply { id = UUID.randomUUID() }
        val publishedAt = OffsetDateTime.now()
        `when`(repo.findById(entity.id!!)).thenReturn(Optional.of(entity))

        service.markAsPublished(EntityId(entity.id!!), publishedAt)

        verify(repo).save(entity)
        assertEquals(publishedAt, entity.publishedAt)
    }

    @Test
    fun `markAsPublished fails when the message does not exist`() {
        val id = UUID.randomUUID()
        `when`(repo.findById(id)).thenReturn(Optional.empty())

        assertThrows(IllegalStateException::class.java) {
            service.markAsPublished(EntityId(id), OffsetDateTime.now())
        }
    }

    private fun payload(): IssueTicketPayload = IssueTicketPayload(
        type = MessageTypes.ORDER_PAID,
        version = 1,
        correlationId = "corr-1",
        data = IssueTicketData(
            orderId = EntityId(UUID.randomUUID()),
            customerId = EntityId(UUID.randomUUID()),
            customerEmail = Email("user@example.com"),
            event = IssueTicketEvent(
                eventId = EntityId(UUID.randomUUID()),
                sessionId = EntityId(UUID.randomUUID()),
                eventTitle = "Concert",
                startsAt = paymentSucceededEvent().occurredAt,
                venueName = "Teatro",
                venueCity = "Torino",
            ),
            lines = emptyList(),
        ),
    )

    private fun entity(
        type: String,
        payload: String,
        createdAt: OffsetDateTime,
        publishedAt: OffsetDateTime?,
    ) = OutgoingMessagesEntity(
        messageType = type,
        payload = payload,
        createdAt = createdAt,
        publishedAt = publishedAt,
    )
}
