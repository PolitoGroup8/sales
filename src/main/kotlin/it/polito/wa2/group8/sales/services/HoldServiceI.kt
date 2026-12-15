package it.polito.wa2.group8.sales.services

import java.util.UUID

interface HoldServiceI {

    fun createHold(
        sessionId: UUID,
        customerId: UUID,
        seatIds: List<UUID>
    ): UUID
}