package it.polito.wa2.group8.sales.exceptions

import java.util.UUID

class SessionNotFoundException(
    val sessionId: UUID
) : RuntimeException(
    "Session not found: $sessionId"
)

class SalesNotOpenException(
    val sessionId: UUID
) : RuntimeException(
    "Sales are not open for session: $sessionId"
)

class SeatsUnavailableException(
    val seatIds: List<UUID>
) : RuntimeException(
    "Seats are unavailable: $seatIds"
)

class InvalidSeatSelectionException(
    reason: String
) : RuntimeException(
    "Invalid seat selection: $reason"
)

class MaxSeatsExceededException(
    val requested: Int,
    val maximum: Int
) : RuntimeException(
    "Requested $requested seats, maximum allowed is $maximum"
)

class HoldNotFoundException(
    val holdId: UUID
) : RuntimeException(
    "Hold not found: $holdId"
)

class HoldAlreadyConvertedException(
    val holdId: UUID
) : RuntimeException(
    "Hold already converted into an order: $holdId"
)