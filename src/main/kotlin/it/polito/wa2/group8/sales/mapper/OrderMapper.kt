package it.polito.wa2.group8.sales.mapper

import it.polito.wa2.group8.sales.db.entities.OrderItemsEntity
import it.polito.wa2.group8.sales.db.entities.OrdersEntity
import it.polito.wa2.group8.sales.domain.CustomerContact
import it.polito.wa2.group8.sales.domain.OrderCreationLine
import it.polito.wa2.group8.sales.domain.OrderDetails
import it.polito.wa2.group8.sales.domain.OrderPrice
import it.polito.wa2.group8.sales.domain.OrderStatus

internal fun OrderItemsEntity.toOrderLine() = OrderCreationLine(
    orderLineId = requireNotNull(id),
    seatId = seat.catalogSeatId,
    label = salesSeatLabel,
    sectorId = seat.catalogSectorId,
    sector = seat.catalogSectorName,
    price = OrderPrice(salesUnitPrice, salesCurrency)
)

internal fun OrdersEntity.toDetails(items: List<OrderItemsEntity>) = OrderDetails(
    orderId = requireNotNull(id),
    eventId = salesSession.catalogEventId,
    sessionId = salesSession.catalogSessionId,
    status = OrderStatus.from(status),
    customerContact = customerEmail?.let { CustomerContact(it, customerName) },
    lines = items.map { it.toOrderLine() },
    total = OrderPrice(totalAmount, currency),
    createdAt = createdAt,
    paymentStartDeadline = expiresAt
)
