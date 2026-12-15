package it.polito.wa2.group8.sales.scheduling

import it.polito.wa2.group8.sales.services.impl.HoldExpirationService
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

@Component
class HoldExpirationScheduler(
    private val expirationService: HoldExpirationService
) {

    private val logger =
        LoggerFactory.getLogger(HoldExpirationScheduler::class.java)

    @Scheduled(
        cron = "\${app.holds.expiration-cron}"
    )
    fun expireHolds() {

        val expired = expirationService.expireBatch()

        if (expired > 0) {
            logger.info("Expired {} holds", expired)
        }
    }
}