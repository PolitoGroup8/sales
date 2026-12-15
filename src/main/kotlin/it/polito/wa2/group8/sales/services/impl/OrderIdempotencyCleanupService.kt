package it.polito.wa2.group8.sales.services.impl

import it.polito.wa2.group8.sales.repositories.OrderIdempotencyRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.OffsetDateTime

@Service
class OrderIdempotencyCleanupService(
    private val repository: OrderIdempotencyRepository,
    private val clock: Clock
) {

    @Transactional
    fun deleteExpiredBatch(): Int {

        val now = OffsetDateTime.now(clock)

        return repository.deleteExpiredBatch(
            now = now,
            batchSize = 500
        )
    }
}