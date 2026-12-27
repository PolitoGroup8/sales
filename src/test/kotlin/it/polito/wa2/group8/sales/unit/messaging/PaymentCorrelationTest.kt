package it.polito.wa2.group8.sales.unit.messaging

import it.polito.wa2.group8.sales.db.entities.OutgoingMessagesEntity
import it.polito.wa2.group8.sales.messaging.consumer.PaymentsEventConsumer
import it.polito.wa2.group8.sales.messaging.dto.RabbitEventDTO
import it.polito.wa2.group8.sales.messaging.service.impl.PaymentsEventHandler
import it.polito.wa2.group8.sales.repositories.OrderItemsRepoI
import it.polito.wa2.group8.sales.repositories.OrdersRepoI
import it.polito.wa2.group8.sales.repositories.OutgoingMessagesRepoI
import it.polito.wa2.group8.sales.services.IncomingMessagesServiceI
import it.polito.wa2.group8.sales.services.impl.OrderService
import it.polito.wa2.group8.sales.services.impl.OutgoingMessagesService
import it.polito.wa2.group8.sales.unit.TestFixtures
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import tools.jackson.databind.JsonNode
import tools.jackson.databind.node.ObjectNode
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.util.Optional
import java.util.UUID

class PaymentCorrelationTest {
    private val mapper = jacksonObjectMapper()
    private val payment = mapper.valueToTree<ObjectNode>(TestFixtures.paymentSucceededEventDto())

    @Test
    fun `ORDER_PAID preserves the correlationId received from Payments`() {
        payment.put("correlationId", "acquisto-prova-1")

        val message = consumeAndReadOutbox()

        assertEquals("acquisto-prova-1", message.get("correlationId").asString())
        assertFalse(message.get("data").has("correlationId"))
    }

    @Test
    fun `legacy payment without correlationId receives a new ID`() {
        payment.remove("correlationId")
        UUID.fromString(consumeAndReadOutbox().get("correlationId").asString())
    }

    @Test
    fun `null correlationId is replaced in ORDER_PAID`() {
        payment.putNull("correlationId")
        UUID.fromString(consumeAndReadOutbox().get("correlationId").asString())
    }

    private fun consumeAndReadOutbox(): JsonNode {
        val inbox = mock<IncomingMessagesServiceI>()
        val orders = mock<OrdersRepoI>()
        val items = mock<OrderItemsRepoI>()
        val outbox = mock<OutgoingMessagesRepoI>()
        val order = TestFixtures.order()
        val item = TestFixtures.orderItem(order, TestFixtures.seat(order.salesSession))
        whenever(inbox.insertIfAbsent(any())).thenReturn(true)
        whenever(orders.findById(TestFixtures.ORDER_ID)).thenReturn(Optional.of(order))
        whenever(items.findAllWithSeatByOrderId(TestFixtures.ORDER_ID)).thenReturn(listOf(item))

        val service = OrderService(orders, mock(), items, mock(), OutgoingMessagesService(outbox, mapper))
        val consumer = PaymentsEventConsumer(PaymentsEventHandler(service, inbox))
        consumer.consume(mapper.treeToValue(payment, RabbitEventDTO::class.java))

        val saved = argumentCaptor<OutgoingMessagesEntity>()
        verify(outbox).save(saved.capture())
        val message = mapper.readTree(saved.firstValue.payload)
        assertEquals("ORDER_PAID", message.get("type").asString())
        return message
    }
}
