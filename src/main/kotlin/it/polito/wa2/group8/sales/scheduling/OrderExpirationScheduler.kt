package it.polito.wa2.group8.sales.scheduling

import it.polito.wa2.group8.sales.services.impl.OrderExpirationService
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

@Component
class OrderExpirationScheduler(
    private val expirationService: OrderExpirationService
) {

    private val logger = LoggerFactory.getLogger(OrderExpirationScheduler::class.java)

    @Scheduled(cron = "\${app.orders.expiration-cron}")
    fun expireOrders() {
        val expired = expirationService.expireBatch()
        if (expired > 0) logger.info("Expired {} orders", expired)
    }
}
