package it.polito.wa2.group8.sales.services.impl

import it.polito.wa2.group8.sales.db.entities.*
import it.polito.wa2.group8.sales.domain.*
import it.polito.wa2.group8.sales.exceptions.*
import it.polito.wa2.group8.sales.repositories.*
import it.polito.wa2.group8.sales.services.OrderCreationServiceI
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.OffsetDateTime
import java.util.UUID

@Service
class OrderCreationService(
    private val holdRepo: HoldRepoI,
    private val holdItemRepo: HoldItemRepoI,
    private val seatsRepo: SessionSeatsRepoI,
    private val ordersRepo: OrdersRepoI,
    private val orderItemsRepo: OrderItemsRepoI,
    private val idempotencyRepo: OrderIdempotencyRepository,
    private val clock: Clock
) : OrderCreationServiceI {

    @Transactional
    override fun createOrder(
        customerId: UUID,
        idempotencyKey: String,
        request: OrderCreationRequest
    ): OrderCreationResult {

        validateRequest(idempotencyKey, request)

        if (!idempotencyRepo.tryLock(customerId, idempotencyKey)) {
            throw OrderCreationInProgressException()
        }

        val requestHash =
            idempotencyRepo.calculateRequestHash(request)

        val previous = idempotencyRepo.findValid(
            customerId = customerId,
            idempotencyKey = idempotencyKey,
            now = OffsetDateTime.now(clock)
        )

        if (previous != null) {

            if (previous.requestHash != requestHash) {
                throw IdempotencyKeyReuseException()
            }

            return previous.result
        }

        val hold = holdRepo.findOwnedHoldForUpdate(
            request.holdId,
            customerId
        ) ?: throw HoldNotFoundException(request.holdId)

        validateHoldStatus(hold)

        val seats = seatsRepo.findSeatsByHoldIdsForUpdate(
            listOf(request.holdId)
        )

        val now = OffsetDateTime.now(clock)

        if (!now.isBefore(hold.expiresAt)) {
            throw HoldExpiredException(request.holdId)
        }

        validateReservedSeats(seats)

        val holdItems = holdItemRepo.findAllByHoldId(
            request.holdId
        )

        val order = createOrderEntity(
            hold,
            request.customerContact
        )

        val orderItems = createOrderItems(
            order,
            holdItems
        )

        hold.status = HoldStatus.CONVERTED

        val result = buildResult(
            order,
            orderItems,
            request.customerContact
        )

        idempotencyRepo.save(
            customerId = customerId,
            idempotencyKey = idempotencyKey,
            requestHash = requestHash,
            result = result,
            now = OffsetDateTime.now(clock)
        )

        return result
    }

    private fun validateRequest(
        idempotencyKey: String,
        request: OrderCreationRequest
    ) {

        if (
            idempotencyKey.isBlank() ||
            idempotencyKey.length !in 8..64
        ) {
            throw InvalidOrderRequestException(
                "Idempotency key must contain 8 to 64 characters"
            )
        }

        val contact = request.customerContact

        if (
            contact.email.isBlank() ||
            contact.email.length > 254 ||
            !contact.email.matches(Regex("""[^\s@]+@[^\s@]+"""))
        ) {
            throw InvalidOrderRequestException(
                "Invalid customer email"
            )
        }

        if (
            contact.name != null &&
            (contact.name.isBlank() || contact.name.length > 200)
        ) {
            throw InvalidOrderRequestException(
                "Invalid customer name"
            )
        }
    }

    private fun validateHoldStatus(
        hold: HoldEntity
    ) {

        val holdId = requireNotNull(hold.id)

        when (hold.status) {

            HoldStatus.EXPIRED ->
                throw HoldExpiredException(holdId)

            HoldStatus.RELEASED ->
                throw HoldReleasedException(holdId)

            HoldStatus.CONVERTED ->
                throw HoldAlreadyConvertedException(holdId)

            HoldStatus.ACTIVE -> Unit
        }
    }

    private fun validateReservedSeats(
        seats: List<SessionSeatEntity>
    ) {

        check(seats.isNotEmpty()) {
            "Cannot convert a hold without seats"
        }

        check(
            seats.all { it.status == SeatStatus.HELD.name }
        ) {
            "Hold contains seats that are not HELD"
        }
    }

    private fun createOrderEntity(
        hold: HoldEntity,
        contact: CustomerContact
    ): OrdersEntity {

        val order = OrdersEntity(
            salesSession = hold.salesSession,
            customerId = hold.customerId,
            totalAmount = hold.totalAmount,
            currency = hold.currency,
            status = OrderStatus.PENDING_PAYMENT.name,
            expiresAt = hold.expiresAt,
            hold = hold,
            customerEmail = contact.email,
            customerName = contact.name
        )

        return ordersRepo.saveAndFlush(order)
    }

    private fun createOrderItems(
        order: OrdersEntity,
        holdItems: List<HoldItemEntity>
    ): List<OrderItemsEntity> {

        check(holdItems.isNotEmpty()) {
            "Cannot create an order without items"
        }

        val items = holdItems.map { item ->

            OrderItemsEntity(
                order = order,
                seat = item.seat,
                salesSeatLabel = item.seat.catalogSeatLabel,
                salesUnitPrice = item.unitPrice,
                salesCurrency = order.currency
            )
        }

        return orderItemsRepo.saveAllAndFlush(items)
    }

    private fun buildResult(
        order: OrdersEntity,
        items: List<OrderItemsEntity>,
        contact: CustomerContact
    ): OrderCreationResult {

        val session = order.salesSession

        val lines = items.map { item ->

            OrderCreationLine(
                orderLineId = requireNotNull(item.id),
                seatId = item.seat.catalogSeatId,
                label = item.salesSeatLabel,
                sectorId = item.seat.catalogSectorId,
                sector = item.seat.catalogSectorName,
                price = OrderPrice(
                    amount = item.salesUnitPrice,
                    currency = item.salesCurrency
                )
            )
        }

        return OrderCreationResult(
            orderId = requireNotNull(order.id),
            eventId = session.catalogEventId,
            sessionId = session.catalogSessionId,
            status = OrderStatus.PENDING_PAYMENT,
            customerContact = contact,
            lines = lines,
            total = OrderPrice(
                amount = order.totalAmount,
                currency = order.currency
            ),
            createdAt = order.createdAt,
            paymentStartDeadline = order.expiresAt
        )
    }

}