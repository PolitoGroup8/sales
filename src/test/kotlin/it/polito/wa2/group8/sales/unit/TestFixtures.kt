package it.polito.wa2.group8.sales.unit

import it.polito.wa2.group8.sales.db.entities.OrderItemsEntity
import it.polito.wa2.group8.sales.db.entities.OrdersEntity
import it.polito.wa2.group8.sales.db.entities.SalesSessionEntity
import it.polito.wa2.group8.sales.db.entities.SessionSeatEntity
import it.polito.wa2.group8.sales.domain.Currency
import it.polito.wa2.group8.sales.domain.OrderStatus
import it.polito.wa2.group8.sales.domain.SeatStatus
import it.polito.wa2.group8.sales.domain.types.Amount
import it.polito.wa2.group8.sales.domain.types.EntityId
import it.polito.wa2.group8.sales.messaging.constant.MessageTypes
import it.polito.wa2.group8.sales.messaging.domain.Money
import it.polito.wa2.group8.sales.messaging.domain.PaymentSucceeded
import it.polito.wa2.group8.sales.messaging.domain.PaymentSucceededEvent
import it.polito.wa2.group8.sales.messaging.dto.MoneyDTO
import it.polito.wa2.group8.sales.messaging.dto.PaymentSucceededDTO
import it.polito.wa2.group8.sales.messaging.dto.PaymentSucceededEventDTO
import java.time.OffsetDateTime
import java.util.UUID
import kotlin.time.Instant

object TestFixtures {

    val EVENT_ID: UUID = UUID.fromString("9b1deb4d-3b7d-4bad-9bdd-2b0d7b3dcb6d")
    val ORDER_ID: UUID = UUID.fromString("66666666-6666-6666-6666-666666666662")
    val PAYMENT_ID: UUID = UUID.fromString("77777777-7777-7777-7777-777777777772")
    val CUSTOMER_ID: UUID = UUID.fromString("11111111-1111-1111-1111-111111111111")
    val SESSION_ID: UUID = UUID.fromString("22222222-2222-2222-2222-222222222222")
    val SEAT_ID: UUID = UUID.fromString("33333333-3333-3333-3333-333333333332")
    val CATALOG_EVENT_ID: UUID = UUID.fromString("44444444-4444-4444-4444-444444444444")
    val CATALOG_SESSION_ID: UUID = UUID.fromString("55555555-5555-5555-5555-555555555555")
    val CATALOG_SEAT_ID: UUID = UUID.fromString("66666666-6666-6666-6666-666666666666")
    val SECTOR_ID: UUID = UUID.fromString("77777777-7777-7777-7777-777777777777")

    fun paymentSucceeded(
        orderId: UUID = ORDER_ID,
        paymentId: UUID = PAYMENT_ID,
    ) = PaymentSucceeded(
        amount = Money(Currency.EUR, Amount("50.00")),
        orderId = EntityId(orderId),
        paymentId = EntityId(paymentId),
    )

    fun paymentSucceededEvent(
        eventId: UUID = EVENT_ID,
        orderId: UUID = ORDER_ID,
        paymentId: UUID = PAYMENT_ID,
    ) = PaymentSucceededEvent(
        eventId = EntityId(eventId),
        occurredAt = Instant.parse("2026-11-20T20:30:00Z"),
        message = "Payment succeeded",
        type = MessageTypes.PAYMENT_SUCCESS,
        payload = paymentSucceeded(orderId, paymentId),
    )

    fun paymentSucceededEventDto(
        eventId: UUID = EVENT_ID,
        orderId: UUID = ORDER_ID,
        paymentId: UUID = PAYMENT_ID,
        correlationId: String? = null,
    ) = PaymentSucceededEventDTO(
        eventId = eventId.toString(),
        occurredAt = "2026-11-20T20:30:00Z",
        type = MessageTypes.PAYMENT_SUCCESS.wireValue,
        message = "Payment succeeded",
        payload = PaymentSucceededDTO(
            amount = MoneyDTO(amount = "50.00", currency = "EUR"),
            orderId = orderId.toString(),
            paymentId = paymentId.toString(),
        ),
        correlationId = correlationId,
    )

    fun salesSession() = SalesSessionEntity(
        catalogEventId = CATALOG_EVENT_ID,
        catalogSessionId = CATALOG_SESSION_ID,
        catalogVenueId = UUID.randomUUID(),
        catalogEventName = "Concert",
        catalogSessionStartAt = OffsetDateTime.parse("2026-12-01T20:00:00Z"),
        catalogSalesStartAt = OffsetDateTime.parse("2026-11-01T00:00:00Z"),
        catalogSalesEndAt = OffsetDateTime.parse("2026-12-01T18:00:00Z"),
        catalogMaxTicketsPerOrder = 4,
        catalogVenueName = "Teatro",
        catalogVenueCity = "Torino",
        snapshotVersion = 1,
    ).apply { id = SESSION_ID }

    fun order(
        session: SalesSessionEntity = salesSession(),
        status: String = OrderStatus.PENDING_PAYMENT.name,
        customerEmail: String? = "mario.rossi@example.test",
        customerName: String? = "Mario Rossi",
    ) = OrdersEntity(
        salesSession = session,
        customerId = CUSTOMER_ID,
        totalAmount = "50.00",
        currency = "EUR",
        status = status,
        expiresAt = OffsetDateTime.parse("2026-11-20T20:45:00Z"),
        customerEmail = customerEmail,
        customerName = customerName,
        paymentRequestedAt = OffsetDateTime.parse("2026-11-20T20:29:00Z"),
    ).apply { id = ORDER_ID }

    fun seat(
        session: SalesSessionEntity = salesSession(),
        status: String = SeatStatus.HELD.name,
    ) = SessionSeatEntity(
        salesSession = session,
        catalogSectorId = SECTOR_ID,
        catalogSeatId = CATALOG_SEAT_ID,
        catalogSeatLabel = "A2",
        catalogSectorName = "Platea",
        status = status,
        catalogPrice = "50.00",
        catalogCurrency = "EUR",
    ).apply { id = SEAT_ID }

    fun orderItem(
        order: OrdersEntity = order(),
        seat: SessionSeatEntity = seat(),
    ) = OrderItemsEntity(
        order = order,
        seat = seat,
        salesSeatLabel = "A2",
        salesUnitPrice = "50.00",
        salesCurrency = "EUR",
    ).apply { id = UUID.randomUUID() }
}
