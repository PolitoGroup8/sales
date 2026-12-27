package it.polito.wa2.group8.sales.services.impl

import it.polito.wa2.group8.sales.domain.OrderPrice
import it.polito.wa2.group8.sales.domain.SeatAvailability
import it.polito.wa2.group8.sales.domain.SeatStatus
import it.polito.wa2.group8.sales.domain.SessionAvailability
import it.polito.wa2.group8.sales.exceptions.SessionNotFoundException
import it.polito.wa2.group8.sales.repositories.SessionSeatsRepoI
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
class SeatAvailabilityService(
    private val seatsRepo: SessionSeatsRepoI
) {

    @Transactional(readOnly = true)
    fun getAvailability(
        sessionId: UUID
    ): SessionAvailability {

        val seats = seatsRepo
            .findAvailabilityByCatalogSessionId(sessionId)

        val session = seats.firstOrNull()?.salesSession
            ?: throw SessionNotFoundException(sessionId)

        return SessionAvailability(
            sessionId = session.catalogSessionId,
            maxSeatsPerOrder = session.catalogMaxTicketsPerOrder,
            salesOpensAt = session.catalogSalesStartAt,
            salesClosesAt = session.catalogSalesEndAt,
            seats = seats.map { seat ->

                check(seat.catalogCurrency == "EUR") {
                    "Unsupported currency: ${seat.catalogCurrency}"
                }

                SeatAvailability(
                    seatId = seat.catalogSeatId,
                    label = seat.catalogSeatLabel,
                    sectorId = seat.catalogSectorId,
                    sector = seat.catalogSectorName,
                    status = SeatStatus.from(seat.status),
                    price = OrderPrice(
                        amount = seat.catalogPrice
                            .toBigDecimal()
                            .setScale(2)
                            .toPlainString(),
                        currency = seat.catalogCurrency
                    )
                )
            }
        )
    }
}