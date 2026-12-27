package it.polito.wa2.group8.sales.services.impl

import it.polito.wa2.group8.sales.domain.HoldStatus
import it.polito.wa2.group8.sales.domain.SeatStatus
import it.polito.wa2.group8.sales.repositories.HoldRepoI
import it.polito.wa2.group8.sales.repositories.SessionSeatsRepoI
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.OffsetDateTime

@Service
class HoldExpirationService(
    private val holdRepo: HoldRepoI,
    private val seatsRepo: SessionSeatsRepoI,
    private val clock: Clock
) {

    @Transactional
    fun expireBatch(): Int {

        val now = OffsetDateTime.now(clock)

        val expiredHolds = holdRepo.findExpiredForUpdate(
            now = now,
            batchSize = 100
        )

        if (expiredHolds.isEmpty()) {
            return 0
        }

        val holdIds = expiredHolds.map {
            requireNotNull(it.id)
        }

        val seats = seatsRepo.findSeatsByHoldIdsForUpdate(
            holdIds
        )

        check(seats.all { it.status == SeatStatus.HELD.name }) {
            "Expired holds contain seats that are not HELD"
        }

        seats.forEach { seat ->
            seat.status = SeatStatus.FREE.name
        }

        expiredHolds.forEach { hold ->
            hold.status = HoldStatus.EXPIRED
        }

        return expiredHolds.size
    }
}