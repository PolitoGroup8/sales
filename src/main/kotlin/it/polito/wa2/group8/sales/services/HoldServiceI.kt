package it.polito.wa2.group8.sales.services

import java.util.UUID
import it.polito.wa2.group8.sales.domain.HoldDetails

interface HoldServiceI {

    fun createHold(
        sessionId: UUID,
        customerId: UUID,
        seatIds: List<UUID>
    ): UUID

    fun getHold(
        holdId: UUID,
        customerId: UUID
    ): HoldDetails

    fun releaseHold(
        holdId: UUID,
        customerId: UUID
    )

    fun createHoldWithDetails(
        sessionId: UUID,
        customerId: UUID,
        seatIds: List<UUID>
    ): HoldDetails
}