package it.polito.wa2.group8.sales.services.impl

import it.polito.wa2.group8.sales.domain.OrderStatus
import it.polito.wa2.group8.sales.domain.SeatStatus
import it.polito.wa2.group8.sales.repositories.OrdersRepoI
import it.polito.wa2.group8.sales.repositories.SessionSeatsRepoI
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.OffsetDateTime

@Service
class OrderExpirationService(
    private val ordersRepo: OrdersRepoI,
    private val seatsRepo: SessionSeatsRepoI,
    private val clock: Clock
) {

    /** Expires only the orders whose payment was never requested: the others wait for Payments. */
    @Transactional
    fun expireBatch(): Int {
        val now = OffsetDateTime.now(clock)
        val orders = ordersRepo.findExpiredForUpdate(now, batchSize = 100)
        if (orders.isEmpty()) return 0

        val seats = seatsRepo.findSeatsByOrderIdsForUpdate(orders.map { requireNotNull(it.id) })
        check(seats.all { it.status == SeatStatus.HELD.name }) {
            "Expired orders contain seats that are not HELD"
        }

        seats.forEach { it.status = SeatStatus.FREE.name }
        orders.forEach {
            it.status = OrderStatus.EXPIRED.name
            it.updatedAt = now
        }
        return orders.size
    }
}
