package it.polito.wa2.group8.sales.domain

import java.time.OffsetDateTime
import java.util.UUID

data class HoldDetails(
    val holdId: UUID,
    val sessionId: UUID,
    val status: HoldStatus,
    val seats: List<HeldSeat>,
    val totalAmount: String,
    val currency: String,
    val expiresAt: OffsetDateTime,
    val orderId: UUID?
)

data class HeldSeat(
    val seatId: UUID,
    val label: String,
    val sectorId: UUID,
    val sector: String,
    val unitPrice: String
)