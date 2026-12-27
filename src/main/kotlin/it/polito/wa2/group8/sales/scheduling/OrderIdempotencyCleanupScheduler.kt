package it.polito.wa2.group8.sales.scheduling

import it.polito.wa2.group8.sales.services.impl.OrderIdempotencyCleanupService
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

@Component
class OrderIdempotencyCleanupScheduler(
    private val cleanupService: OrderIdempotencyCleanupService
) {

    private val logger = LoggerFactory.getLogger(
        OrderIdempotencyCleanupScheduler::class.java
    )

    @Scheduled(
        cron = "\${app.idempotency.cleanup-cron}"
    )
    fun cleanupExpiredKeys() {

        val deleted = cleanupService.deleteExpiredBatch()

        if (deleted > 0) {
            logger.info(
                "Deleted {} expired idempotency keys",
                deleted
            )
        }
    }
}