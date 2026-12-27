package it.polito.wa2.group8.sales.services.impl

import it.polito.wa2.group8.sales.db.entities.HoldEntity
import it.polito.wa2.group8.sales.db.entities.HoldItemEntity
import it.polito.wa2.group8.sales.db.entities.SessionSeatEntity
import it.polito.wa2.group8.sales.domain.SeatStatus
import it.polito.wa2.group8.sales.exceptions.*
import it.polito.wa2.group8.sales.repositories.*
import it.polito.wa2.group8.sales.services.HoldServiceI
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Clock
import java.time.OffsetDateTime
import java.util.UUID
import it.polito.wa2.group8.sales.domain.HoldDetails
import it.polito.wa2.group8.sales.domain.HeldSeat
import it.polito.wa2.group8.sales.domain.HoldStatus

@Service
class HoldService(
    private val sessionsRepo: SalesSessionsRepoI,
    private val seatsRepo: SessionSeatsRepoI,
    private val holdRepo: HoldRepoI,
    private val holdItemRepo: HoldItemRepoI,
    private val clock: Clock,
    private val ordersRepo: OrdersRepoI,
) : HoldServiceI {

    @Transactional
    override fun createHold(
        sessionId: UUID,
        customerId: UUID,
        seatIds: List<UUID>
    ): UUID {

        val session = sessionsRepo.findByCatalogSessionId(sessionId)
            ?: throw SessionNotFoundException(sessionId)

        validateSelection(
            seatIds,
            session.catalogMaxTicketsPerOrder
        )

        val seats = seatsRepo.findSeatsForUpdate(
            requireNotNull(session.id),
            seatIds
        )

        val now = OffsetDateTime.now(clock)

        if (
            now.isBefore(session.catalogSalesStartAt) ||
            !now.isBefore(session.catalogSalesEndAt)
        ) {
            throw SalesNotOpenException(sessionId)
        }

        validateAvailability(seats, seatIds)

        val total = calculateTotal(seats)

        val hold = holdRepo.save(
            HoldEntity(
                salesSession = session,
                customerId = customerId,
                totalAmount = total,
                createdAt = now,
                expiresAt = now.plusMinutes(10)
            )
        )

        val items = seats.map { seat ->
            HoldItemEntity(
                hold = hold,
                seat = seat,
                unitPrice = seat.catalogPrice
                    .toBigDecimal()
                    .setScale(2)
                    .toPlainString()
            )
        }

        holdItemRepo.saveAll(items)

        seats.forEach { seat ->
            seat.status = SeatStatus.HELD.name
        }

        return requireNotNull(hold.id)
    }

    private fun validateSelection(
        seatIds: List<UUID>,
        maxTickets: Int
    ) {
        if (seatIds.isEmpty()) {
            throw InvalidSeatSelectionException(
                "At least one seat is required"
            )
        }

        if (seatIds.size != seatIds.distinct().size) {
            throw InvalidSeatSelectionException(
                "Duplicate seats are not allowed"
            )
        }

        if (seatIds.size > maxTickets) {
            throw MaxSeatsExceededException(
                requested = seatIds.size,
                maximum = maxTickets
            )
        }
    }

    private fun validateAvailability(
        seats: List<SessionSeatEntity>,
        requestedSeatIds: List<UUID>
    ) {
        if (seats.size != requestedSeatIds.size) {
            throw InvalidSeatSelectionException(
                "One or more seats do not belong to this session"
            )
        }

        val unavailableSeats = seats
            .filter { it.status != SeatStatus.FREE.name }
            .map { it.catalogSeatId }

        if (unavailableSeats.isNotEmpty()) {
            throw SeatsUnavailableException(unavailableSeats)
        }
    }

    private fun calculateTotal(
        seats: List<SessionSeatEntity>
    ): String {

        val total = seats.fold(BigDecimal.ZERO) { sum, seat ->

            check(seat.catalogCurrency == "EUR") {
                "Unsupported currency: ${seat.catalogCurrency}"
            }

            val price = seat.catalogPrice
                .toBigDecimal()
                .setScale(2)

            sum + price
        }

        val amount = total.toPlainString()

        check(amount.length <= 10) {
            "Total amount exceeds database capacity"
        }

        return amount
    }

    private fun effectiveStatus(
        hold: HoldEntity,
        now: OffsetDateTime
    ): HoldStatus {

        if (
            hold.status == HoldStatus.ACTIVE &&
            !now.isBefore(hold.expiresAt)
        ) {
            return HoldStatus.EXPIRED
        }

        return hold.status
    }

    @Transactional(readOnly = true)
    override fun getHold(
        holdId: UUID,
        customerId: UUID
    ): HoldDetails {

        val hold = holdRepo.findByIdAndCustomerId(
            holdId,
            customerId
        ) ?: throw HoldNotFoundException(holdId)

        val status = effectiveStatus(
            hold,
            OffsetDateTime.now(clock)
        )

        val items = holdItemRepo.findAllByHoldId(holdId)

        val seats = items.map { item ->
            HeldSeat(
                seatId = item.seat.catalogSeatId,
                label = item.seat.catalogSeatLabel,
                sectorId = item.seat.catalogSectorId,
                sector = item.seat.catalogSectorName,
                unitPrice = item.unitPrice
            )
        }

        val orderId = if (status == HoldStatus.CONVERTED) {
            checkNotNull(ordersRepo.findByHoldId(holdId)?.id) {
                "Converted hold has no associated order: $holdId"
            }
        } else {
            null
        }

        return HoldDetails(
            holdId = requireNotNull(hold.id),
            sessionId = hold.salesSession.catalogSessionId,
            status = status,
            seats = seats,
            totalAmount = hold.totalAmount,
            currency = hold.currency,
            expiresAt = hold.expiresAt,
            orderId = orderId
        )
    }

    @Transactional
    override fun releaseHold(
        holdId: UUID,
        customerId: UUID
    ) {

        val hold = holdRepo.findOwnedHoldForUpdate(
            holdId,
            customerId
        ) ?: throw HoldNotFoundException(holdId)

        when (hold.status) {

            HoldStatus.CONVERTED ->
                throw HoldAlreadyConvertedException(holdId)

            HoldStatus.RELEASED,
            HoldStatus.EXPIRED -> return

            HoldStatus.ACTIVE -> {
                val seats =
                    seatsRepo.findSeatsByHoldIdsForUpdate(
                        listOf(holdId)
                    )

                check(seats.isNotEmpty()) {
                    "Hold has no associated seats: $holdId"
                }

                check(
                    seats.all {
                        it.status == SeatStatus.HELD.name
                    }
                ) {
                    "Hold contains seats that are not HELD: $holdId"
                }

                val now = OffsetDateTime.now(clock)

                hold.status = if (now.isBefore(hold.expiresAt)) {
                    HoldStatus.RELEASED
                } else {
                    HoldStatus.EXPIRED
                }

                seats.forEach { seat ->
                    seat.status = SeatStatus.FREE.name
                }
            }
        }
    }

    @Transactional
    override fun createHoldWithDetails(
        sessionId: UUID,
        customerId: UUID,
        seatIds: List<UUID>
    ): HoldDetails {

        val holdId = createHold(
            sessionId,
            customerId,
            seatIds
        )

        return getHold(holdId, customerId)
    }

}