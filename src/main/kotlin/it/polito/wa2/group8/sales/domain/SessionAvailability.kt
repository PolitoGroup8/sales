package it.polito.wa2.group8.sales.domain

import java.time.OffsetDateTime
import java.util.UUID

data class SessionAvailability(
    val sessionId: UUID,
    val maxSeatsPerOrder: Int,
    val salesOpensAt: OffsetDateTime,
    val salesClosesAt: OffsetDateTime,
    val seats: List<SeatAvailability>
)

data class SeatAvailability(
    val seatId: UUID,
    val label: String,
    val sectorId: UUID,
    val sector: String,
    val status: SeatStatus,
    val price: OrderPrice
)