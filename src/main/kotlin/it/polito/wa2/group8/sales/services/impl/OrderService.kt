package it.polito.wa2.group8.sales.services.impl

import it.polito.wa2.group8.sales.correlation.CorrelationId
import it.polito.wa2.group8.sales.db.entities.OrderItemsEntity
import it.polito.wa2.group8.sales.db.entities.OrderPaymentsEntity
import it.polito.wa2.group8.sales.db.entities.OrdersEntity
import it.polito.wa2.group8.sales.domain.OrderDetails
import it.polito.wa2.group8.sales.domain.OrderPage
import it.polito.wa2.group8.sales.domain.OrderStatus
import it.polito.wa2.group8.sales.domain.SeatStatus
import it.polito.wa2.group8.sales.domain.messages.outgoing.IssueTicketData
import it.polito.wa2.group8.sales.domain.messages.outgoing.IssueTicketEvent
import it.polito.wa2.group8.sales.domain.messages.outgoing.IssueTicketLine
import it.polito.wa2.group8.sales.domain.messages.outgoing.IssueTicketPayload
import it.polito.wa2.group8.sales.domain.types.Email
import it.polito.wa2.group8.sales.domain.types.EntityId
import it.polito.wa2.group8.sales.exceptions.InvalidOrderRequestException
import it.polito.wa2.group8.sales.exceptions.OrderDataAnomalyException
import it.polito.wa2.group8.sales.exceptions.OrderNotFoundException
import it.polito.wa2.group8.sales.mapper.toDetails
import it.polito.wa2.group8.sales.messaging.constant.MessageTypes
import it.polito.wa2.group8.sales.messaging.domain.PaymentFailed
import it.polito.wa2.group8.sales.messaging.domain.PaymentSucceeded
import it.polito.wa2.group8.sales.repositories.OrderItemsRepoI
import it.polito.wa2.group8.sales.repositories.OrderPaymentsRepoI
import it.polito.wa2.group8.sales.repositories.OrdersRepoI
import it.polito.wa2.group8.sales.repositories.SessionSeatsRepoI
import it.polito.wa2.group8.sales.services.OrderServiceI
import it.polito.wa2.group8.sales.services.OutgoingMessagesServiceI

import org.slf4j.LoggerFactory
import org.springframework.data.domain.Limit
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.OffsetDateTime
import java.util.UUID
import kotlin.time.toKotlinInstant

@Service
class OrderService(
    private val ordersRepo: OrdersRepoI,
    private val sessionSeatsRepo: SessionSeatsRepoI,
    private val orderItemsRepo: OrderItemsRepoI,
    private val orderPaymentsRepo: OrderPaymentsRepoI,
    private val outgoingMessagesService: OutgoingMessagesServiceI
) : OrderServiceI {

    private val logger = LoggerFactory.getLogger(OrderService::class.java)

    @Transactional(readOnly = true)
    override fun getOrder(orderId: UUID, customerId: UUID): OrderDetails {
        val order = ordersRepo.findByIdAndCustomerId(orderId, customerId)
            ?: throw OrderNotFoundException(orderId)

        return order.toDetails(orderItemsRepo.findAllWithSeatByOrderId(orderId))
    }

    @Transactional(readOnly = true)
    override fun listOrders(customerId: UUID, limit: Int, cursor: UUID?): OrderPage {
        if (limit !in 1..100) {
            throw InvalidOrderRequestException("limit", "Limit must be between 1 and 100.")
        }

        val fetch = Limit.of(limit + 1)
        val orders = if (cursor == null) {
            ordersRepo.findByCustomerIdOrderByCreatedAtDescIdDesc(customerId, fetch)
        } else {
            val anchor = ordersRepo.findByIdAndCustomerId(cursor, customerId)
                ?: throw InvalidOrderRequestException("cursor", "Invalid order cursor.")
            ordersRepo.findOlderOrders(customerId, anchor.createdAt, cursor, fetch)
        }
        if (orders.isEmpty()) return OrderPage(emptyList(), null, limit)

        // Page the orders before loading lines so a multi-seat order never spans pages.
        val page = orders.take(limit)
        val ids = page.map { requireNotNull(it.id) }
        val lines = orderItemsRepo.findAllWithSeatByOrderIds(ids).groupBy { it.order.id }
        return OrderPage(
            items = page.map { it.toDetails(lines[it.id].orEmpty()) },
            nextCursor = if (orders.size > limit) ids.last() else null,
            limit = limit
        )
    }

    @Transactional(rollbackFor = [Exception::class])
    override fun holdPaymentSucceeded(paymentSucceeded: PaymentSucceeded) {
        val payloadOrderId = paymentSucceeded.orderId.value
        val payloadPaymentId = paymentSucceeded.paymentId.value

        logger.debug(
            "Processing payment: orderId={}, paymentId={}",
            payloadOrderId,
            payloadPaymentId
        )

        val orderEntity = ordersRepo.findByIdForUpdate(payloadOrderId)

        if (orderEntity == null) {
            logger.error(
                "Order not found: orderId={}, paymentId={}",
                payloadOrderId,
                payloadPaymentId
            )
            throw OrderNotFoundException(payloadOrderId, payloadPaymentId)
        }
        else {
            val orderEntityId = orderEntity.id!!
            when (val orderEntityStatus = orderEntity.status) {

                OrderStatus.PENDING_PAYMENT.name -> {
                    logger.debug("Order is PENDING_PAYMENT, confirming reservation for orderId={}", orderEntityId)

                    val orderItemsWithSeats  = orderItemsRepo.findAllWithSeatByOrderId(orderEntityId)

                    runChecks(orderEntityId, orderItemsWithSeats)

                    val links = orderPaymentsRepo
                        .findByOrderIdOrPaymentsPaymentId(orderEntityId, payloadPaymentId)

                    val mismatch = findMismatch(orderEntity, paymentSucceeded, links)
                    if (mismatch != null) {
                        // No exception: it would roll back the inbox row, the only copy of the event
                        // left for the investigation, and the queue has no dead-letter exchange.
                        logger.error(
                            "Payment not applied, {}: orderId={}, paymentId={}",
                            mismatch,
                            orderEntityId,
                            payloadPaymentId
                        )
                        return
                    }

                    confirmPayment(
                        orderEntity = orderEntity,
                        orderItemsWithSeats = orderItemsWithSeats ,
                        paymentId = payloadPaymentId,
                        alreadyLinked = links.isNotEmpty()
                    )

                    logger.info(
                        "Order successfully paid. orderId={}, paymentId={}, seatsSold={}",
                        orderEntityId,
                        payloadPaymentId,
                        orderItemsWithSeats.size
                    )
                }

                OrderStatus.PAID.name -> {
                    logger.warn(
                        "Order already paid: orderId={}, paymentId={}",
                        orderEntityId,
                        payloadPaymentId
                    )
                }

                OrderStatus.CANCELLED.name -> {
                    logger.warn(
                        "Payment received for cancelled order: orderId={}, paymentId={}",
                        orderEntityId,
                        payloadPaymentId
                    )
                }

                OrderStatus.EXPIRED.name -> {
                    logger.warn(
                        "Payment received for expired order: orderId={}, paymentId={}",
                        orderEntityId,
                        payloadPaymentId
                    )
                }

                OrderStatus.PAYMENT_FAILED.name -> {
                    logger.warn(
                        "Payment received for order with failed payment: orderId={}, paymentId={}",
                        orderEntityId,
                        payloadPaymentId
                    )
                }

                else -> {
                    throw OrderDataAnomalyException(
                        orderEntityId,
                        "Unknown order status '$orderEntityStatus' for paymentId=$payloadPaymentId"
                    )
                }
            }
        }
    }


    @Transactional(rollbackFor = [Exception::class])
    override fun failPayment(paymentFailed: PaymentFailed) {
        val orderId = paymentFailed.orderId.value
        val paymentId = paymentFailed.paymentId.value
        // The same lock as the success and the expiration: only one of them decides the outcome.
        val order = ordersRepo.findByIdForUpdate(orderId) ?: throw OrderNotFoundException(orderId, paymentId)

        if (order.status != OrderStatus.PENDING_PAYMENT.name) {
            logger.warn(
                "Payment failure ignored, order is {}: orderId={}, paymentId={}", order.status, orderId, paymentId
            )
            return
        }

        val links = orderPaymentsRepo.findByOrderIdOrPaymentsPaymentId(orderId, paymentId)
        if (!isRegisteredAttempt(order, paymentId, links)) {
            // No exception, as for the success: the event must stay in the inbox.
            logger.error(
                "Payment failure not applied, payment attempt not registered for this order: orderId={}, paymentId={}",
                orderId, paymentId
            )
            return
        }

        val items = orderItemsRepo.findAllWithSeatByOrderId(orderId)
        runChecks(orderId, items)

        order.status = OrderStatus.PAYMENT_FAILED.name
        order.updatedAt = OffsetDateTime.now()
        items.forEach { it.seat.status = SeatStatus.FREE.name }
        if (links.isEmpty()) {
            orderPaymentsRepo.save(OrderPaymentsEntity(order = order, paymentsPaymentId = paymentId))
        }

        logger.info(
            "Payment failed, seats released: orderId={}, paymentId={}, reason={}, seats={}",
            orderId, paymentId, paymentFailed.reason, items.size
        )
    }

    private fun isRegisteredAttempt(order: OrdersEntity, paymentId: UUID, links: List<OrderPaymentsEntity>) =
        if (links.isEmpty()) {
            // The answer of Payments may be late or lost: the request alone is enough.
            order.paymentRequestedAt != null
        } else {
            links.any { it.order.id == order.id && it.paymentsPaymentId == paymentId }
        }

    /** Why the payment cannot confirm this order, or null if amount, currency and attempt match. */
    private fun findMismatch(
        order: OrdersEntity,
        payment: PaymentSucceeded,
        links: List<OrderPaymentsEntity>
    ): String? {
        val paid = payment.amount
        return when {
            paid.currency.name != order.currency ->
                "currency ${paid.currency} instead of ${order.currency}"
            // compareTo ignores the scale: 50.0 is 50.00
            paid.amount.value.toBigDecimal().compareTo(order.totalAmount.toBigDecimal()) != 0 ->
                "amount ${paid.amount} instead of ${order.totalAmount}"
            !isRegisteredAttempt(order, payment.paymentId.value, links) -> "payment attempt not registered for this order"
            else -> null
        }
    }

    private fun runChecks(orderEntityId: UUID, items: List<OrderItemsEntity>) {
        if (items.isEmpty()) {
            throw OrderDataAnomalyException(
                orderEntityId,
                "Order in PENDING_PAYMENT has no order_items"
            )
        }

        val nonHeld = items.filter { it.seat.status != SeatStatus.HELD.name }
        if (nonHeld.isNotEmpty()) {
            throw OrderDataAnomalyException(
                orderEntityId,
                "Seats not in HELD status: ${nonHeld.map { it.seat.id }}"
            )
        }
    }

    private fun confirmPayment(
        orderEntity: OrdersEntity,
        orderItemsWithSeats: List<OrderItemsEntity>,
        paymentId: UUID,
        alreadyLinked: Boolean
    ) {
        val now = OffsetDateTime.now()

        orderEntity.status = OrderStatus.PAID.name
        orderEntity.updatedAt = now

        //STEP 1: put order in PAID
        ordersRepo.save(orderEntity)

        orderItemsWithSeats.forEach {
            it.seat.status = SeatStatus.SOLD.name
        }

        val soldItems = orderItemsWithSeats.map {it.seat}

        //STEP 2: put all seats to SOLD
        sessionSeatsRepo.saveAll(
            soldItems
        )

        //STEP 3: link payment id with sold order
        // (already linked if the payment was started from the order endpoint)
        if (!alreadyLinked) {
            orderPaymentsRepo.save(
                OrderPaymentsEntity(
                    order = orderEntity,
                    paymentsPaymentId = paymentId,
                    createdAt = now,
                )
            )
        }

        //STEP 4: populate outbox table with domain event payload
        val issueTicketPayload = buildIssueTicketPayload(orderEntity, orderItemsWithSeats)
        outgoingMessagesService.recordOrderPaid(
            payload = issueTicketPayload,
            occurredAt = now
        )
    }

    private fun buildIssueTicketPayload(
        orderEntity: OrdersEntity,
        orderItemsWithSeats: List<OrderItemsEntity>
    ): IssueTicketPayload {
        val sessionEntity = orderEntity.salesSession
        val customerEmail = orderEntity.customerEmail
            ?: placeholderEmail(orderEntity.customerId)

        return IssueTicketPayload(
            type = MessageTypes.ORDER_PAID,
            version = 1,
            correlationId = CorrelationId.current(),
            data = IssueTicketData(
                orderId = EntityId(orderEntity.id!!),
                customerId = EntityId(orderEntity.customerId),
                customerEmail = Email(customerEmail),
                customerName = orderEntity.customerName,
                event = IssueTicketEvent(
                    eventId = EntityId(sessionEntity.catalogEventId),
                    sessionId = EntityId(sessionEntity.catalogSessionId),
                    eventTitle = sessionEntity.catalogEventName,
                    startsAt = sessionEntity.catalogSessionStartAt.toInstant().toKotlinInstant(),
                    venueName = sessionEntity.catalogVenueName,
                    venueCity = sessionEntity.catalogVenueCity
                ),
                lines = orderItemsWithSeats.map { item ->
                    val seatEntity = item.seat
                    IssueTicketLine(
                        catalogSeatId = EntityId(seatEntity.catalogSeatId),
                        catalogSeatLabel = item.salesSeatLabel,
                        catalogSectorId = EntityId(seatEntity.catalogSectorId),
                        sector = seatEntity.catalogSectorName
                    )
                }
            )
        )
    }

    /** Only for the orders without a contact: the ones created before V3 and the local seed data. */
    private fun placeholderEmail(customerId: UUID): String =
        "user-${customerId}@example.com"
}
