package it.polito.wa2.group8.sales.controllers.dto

import it.polito.wa2.group8.sales.domain.HoldDetails
import it.polito.wa2.group8.sales.domain.HoldStatus
import it.polito.wa2.group8.sales.domain.OrderPrice
import java.time.OffsetDateTime
import java.util.UUID

data class HoldResponse(
    val holdId: UUID,
    val sessionId: UUID,
    val status: HoldStatus,
    val seats: List<HeldSeatResponse>,
    val total: OrderPrice,
    val expiresAt: OffsetDateTime,
    val orderId: UUID?
)

data class HeldSeatResponse(
    val seatId: UUID,
    val label: String,
    val sectorId: UUID,
    val sector: String,
    val price: OrderPrice
)

fun HoldDetails.toResponse(): HoldResponse =
    HoldResponse(
        holdId = holdId,
        sessionId = sessionId,
        status = status,
        seats = seats.map { seat ->
            HeldSeatResponse(
                seatId = seat.seatId,
                label = seat.label,
                sectorId = seat.sectorId,
                sector = seat.sector,
                price = OrderPrice(
                    amount = seat.unitPrice,
                    currency = currency
                )
            )
        },
        total = OrderPrice(
            amount = totalAmount,
            currency = currency
        ),
        expiresAt = expiresAt,
        orderId = orderId
    )