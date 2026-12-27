package it.polito.wa2.group8.sales.unit.services

import it.polito.wa2.group8.sales.correlation.CorrelationId
import it.polito.wa2.group8.sales.db.entities.OrderItemsEntity
import it.polito.wa2.group8.sales.db.entities.OrderPaymentsEntity
import it.polito.wa2.group8.sales.db.entities.OrdersEntity
import it.polito.wa2.group8.sales.domain.OrderStatus
import it.polito.wa2.group8.sales.domain.SeatStatus
import it.polito.wa2.group8.sales.domain.messages.outgoing.IssueTicketPayload
import it.polito.wa2.group8.sales.exceptions.OrderDataAnomalyException
import it.polito.wa2.group8.sales.exceptions.OrderNotFoundException
import it.polito.wa2.group8.sales.messaging.constant.MessageTypes
import it.polito.wa2.group8.sales.repositories.OrderItemsRepoI
import it.polito.wa2.group8.sales.repositories.OrderPaymentsRepoI
import it.polito.wa2.group8.sales.repositories.OrdersRepoI
import it.polito.wa2.group8.sales.repositories.SessionSeatsRepoI
import it.polito.wa2.group8.sales.services.OutgoingMessagesServiceI
import it.polito.wa2.group8.sales.services.impl.OrderService
import it.polito.wa2.group8.sales.unit.TestFixtures.CATALOG_SEAT_ID
import it.polito.wa2.group8.sales.unit.TestFixtures.CUSTOMER_ID
import it.polito.wa2.group8.sales.unit.TestFixtures.ORDER_ID
import it.polito.wa2.group8.sales.unit.TestFixtures.PAYMENT_ID
import it.polito.wa2.group8.sales.unit.TestFixtures.order
import it.polito.wa2.group8.sales.unit.TestFixtures.orderItem
import it.polito.wa2.group8.sales.unit.TestFixtures.paymentSucceeded
import it.polito.wa2.group8.sales.unit.TestFixtures.salesSession
import it.polito.wa2.group8.sales.unit.TestFixtures.seat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.any
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.verifyNoMoreInteractions
import java.time.OffsetDateTime
import java.util.Optional

class OrderServiceTest {

    private val ordersRepo = mock(OrdersRepoI::class.java)
    private val sessionSeatsRepo = mock(SessionSeatsRepoI::class.java)
    private val orderItemsRepo = mock(OrderItemsRepoI::class.java)
    private val orderPaymentsRepo = mock(OrderPaymentsRepoI::class.java)
    private val outgoingMessagesService = mock(OutgoingMessagesServiceI::class.java)
    private val service = OrderService(
        ordersRepo,
        sessionSeatsRepo,
        orderItemsRepo,
        orderPaymentsRepo,
        outgoingMessagesService,
    )

    @Test
    fun `reading an order only loads the owned order and its items`() {
        val order = order(status = OrderStatus.PAID.name)
        val item = orderItem(order)
        `when`(ordersRepo.findByIdAndCustomerId(ORDER_ID, CUSTOMER_ID)).thenReturn(order)
        `when`(orderItemsRepo.findAllWithSeatByOrderId(ORDER_ID)).thenReturn(listOf(item))

        val result = service.getOrder(ORDER_ID, CUSTOMER_ID)

        assertEquals(OrderStatus.PAID, result.status)
        assertEquals(item.id, result.lines.single().orderLineId)
        verify(ordersRepo).findByIdAndCustomerId(ORDER_ID, CUSTOMER_ID)
        verify(orderItemsRepo).findAllWithSeatByOrderId(ORDER_ID)
        verifyNoMoreInteractions(ordersRepo, orderItemsRepo)
        verifyNoInteractions(sessionSeatsRepo, orderPaymentsRepo, outgoingMessagesService)
    }

    @Test
    fun `missing or foreign order stops before accessing items`() {
        assertThrows(OrderNotFoundException::class.java) {
            service.getOrder(ORDER_ID, CUSTOMER_ID)
        }
        verify(ordersRepo).findByIdAndCustomerId(ORDER_ID, CUSTOMER_ID)
        verifyNoMoreInteractions(ordersRepo)
        verifyNoInteractions(orderItemsRepo, sessionSeatsRepo, orderPaymentsRepo, outgoingMessagesService)
    }

    @Test
    fun `valid payment confirms order, seats and payment, and writes to outbox`() {
        val session = salesSession()
        val order = order(session)
        val seat = seat(session)
        val item = orderItem(order, seat)
        stubPendingOrder(order, listOf(item))

        CorrelationId.with("corr-1") { service.holdPaymentSucceeded(paymentSucceeded()) }

        assertEquals(OrderStatus.PAID.name, order.status)
        verify(ordersRepo).save(order)
        verify(sessionSeatsRepo).saveAll(listOf(seat))
        assertEquals(SeatStatus.SOLD.name, seat.status)

        val paymentCaptor = argumentCaptor<OrderPaymentsEntity>()
        verify(orderPaymentsRepo).save(paymentCaptor.capture())
        assertEquals(PAYMENT_ID, paymentCaptor.firstValue.paymentsPaymentId)
        assertEquals(order, paymentCaptor.firstValue.order)

        val payloadCaptor = argumentCaptor<IssueTicketPayload>()
        val timeCaptor = argumentCaptor<OffsetDateTime>()
        verify(outgoingMessagesService).recordOrderPaid(payloadCaptor.capture(), timeCaptor.capture())
        val payload = payloadCaptor.firstValue
        assertEquals(MessageTypes.ORDER_PAID, payload.type)
        assertEquals(1, payload.version)
        assertEquals("corr-1", payload.correlationId)
        assertEquals(ORDER_ID, payload.data.orderId.value)
        assertEquals(CUSTOMER_ID, payload.data.customerId.value)
        assertEquals("mario.rossi@example.test", payload.data.customerEmail.value)
        assertEquals("Mario Rossi", payload.data.customerName)
        assertEquals("Concert", payload.data.event.eventTitle)
        assertEquals("Torino", payload.data.event.venueCity)
        assertEquals(1, payload.data.lines.size)
        assertEquals(CATALOG_SEAT_ID, payload.data.lines[0].catalogSeatId.value)
        assertEquals("A2", payload.data.lines[0].catalogSeatLabel)
    }

    @Test
    fun `an order without a contact is still confirmed, with a placeholder email`() {
        val order = order(customerEmail = null, customerName = null)
        stubPendingOrder(order, listOf(orderItem(order)))

        service.holdPaymentSucceeded(paymentSucceeded())

        val payloadCaptor = argumentCaptor<IssueTicketPayload>()
        verify(outgoingMessagesService).recordOrderPaid(payloadCaptor.capture(), any())
        assertEquals("user-$CUSTOMER_ID@example.com", payloadCaptor.firstValue.data.customerEmail.value)
    }

    @Test
    fun `missing order throws OrderNotFoundException without writing`() {
        `when`(ordersRepo.findById(ORDER_ID)).thenReturn(Optional.empty())

        assertThrows(OrderNotFoundException::class.java) {
            service.holdPaymentSucceeded(paymentSucceeded())
        }

        verify(ordersRepo).findById(ORDER_ID)
        verify(ordersRepo, never()).save(any<OrdersEntity>())
        verifyNoInteractions(orderItemsRepo, sessionSeatsRepo, orderPaymentsRepo, outgoingMessagesService)
    }

    @ParameterizedTest
    @ValueSource(strings = ["PAID", "CANCELLED", "EXPIRED", "PAYMENT_FAILED"])
    fun `non-payable statuses are idempotent and produce no outbox`(status: String) {
        val order = order(status = status)
        `when`(ordersRepo.findById(ORDER_ID)).thenReturn(Optional.of(order))

        service.holdPaymentSucceeded(paymentSucceeded())

        assertEquals(status, order.status)
        verify(ordersRepo, never()).save(any<OrdersEntity>())
        verifyNoInteractions(orderItemsRepo, sessionSeatsRepo, orderPaymentsRepo, outgoingMessagesService)
    }

    @Test
    fun `unknown status throws OrderDataAnomalyException`() {
        val order = order(status = "MYSTERY")
        `when`(ordersRepo.findById(ORDER_ID)).thenReturn(Optional.of(order))

        assertThrows(OrderDataAnomalyException::class.java) {
            service.holdPaymentSucceeded(paymentSucceeded())
        }

        verifyNoInteractions(orderItemsRepo, sessionSeatsRepo, orderPaymentsRepo, outgoingMessagesService)
    }

    @Test
    fun `PENDING_PAYMENT order with no items throws anomaly without writing`() {
        val order = order()
        `when`(ordersRepo.findById(ORDER_ID)).thenReturn(Optional.of(order))
        `when`(orderItemsRepo.findAllWithSeatByOrderId(ORDER_ID)).thenReturn(emptyList())

        assertThrows(OrderDataAnomalyException::class.java) {
            service.holdPaymentSucceeded(paymentSucceeded())
        }

        assertEquals(OrderStatus.PENDING_PAYMENT.name, order.status)
        verify(ordersRepo, never()).save(any<OrdersEntity>())
        verifyNoInteractions(sessionSeatsRepo, orderPaymentsRepo, outgoingMessagesService)
    }

    @Test
    fun `seat not in HELD throws anomaly without writing`() {
        val session = salesSession()
        val order = order(session)
        val seat = seat(session, SeatStatus.FREE.name)
        `when`(ordersRepo.findById(ORDER_ID)).thenReturn(Optional.of(order))
        `when`(orderItemsRepo.findAllWithSeatByOrderId(ORDER_ID)).thenReturn(listOf(orderItem(order, seat)))

        assertThrows(OrderDataAnomalyException::class.java) {
            service.holdPaymentSucceeded(paymentSucceeded())
        }

        assertEquals(SeatStatus.FREE.name, seat.status)
        verify(ordersRepo, never()).save(any<OrdersEntity>())
        verifyNoInteractions(sessionSeatsRepo, orderPaymentsRepo, outgoingMessagesService)
    }

    private fun stubPendingOrder(order: OrdersEntity, items: List<OrderItemsEntity>) {
        `when`(ordersRepo.findById(ORDER_ID)).thenReturn(Optional.of(order))
        `when`(orderItemsRepo.findAllWithSeatByOrderId(ORDER_ID)).thenReturn(items)
    }
}
