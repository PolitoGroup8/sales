package it.polito.wa2.group8.sales.repositories

import it.polito.wa2.group8.sales.db.entities.OrdersEntity
import jakarta.persistence.LockModeType
import org.springframework.data.domain.Limit
import org.springframework.data.jpa.repository.EntityGraph
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import java.time.OffsetDateTime
import java.util.UUID

interface OrdersRepoI : JpaRepository<OrdersEntity, UUID> {
    fun findByHoldId(holdId: UUID): OrdersEntity?

    /** To be used by whoever changes the status: payment start, payment outcome and expiration compete. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM OrdersEntity o WHERE o.id = :id")
    fun findByIdForUpdate(id: UUID): OrdersEntity?

    @Query(
        nativeQuery = true,
        value = """
            SELECT *
            FROM orders
            WHERE status = 'PENDING_PAYMENT'
              AND payment_requested_at IS NULL
              AND expires_at <= :now
            ORDER BY expires_at, id
            LIMIT :batchSize
            FOR UPDATE SKIP LOCKED
        """
    )
    fun findExpiredForUpdate(now: OffsetDateTime, batchSize: Int): List<OrdersEntity>

    @EntityGraph(attributePaths = ["salesSession"])
    fun findByIdAndCustomerId(id: UUID, customerId: UUID): OrdersEntity?

    @EntityGraph(attributePaths = ["salesSession"])
    fun findByCustomerIdOrderByCreatedAtDescIdDesc(customerId: UUID, limit: Limit): List<OrdersEntity>

    @EntityGraph(attributePaths = ["salesSession"])
    @Query("""
        SELECT o FROM OrdersEntity o
        WHERE o.customerId = :customerId
          AND (o.createdAt, o.id) < (:createdAt, :id)
        ORDER BY o.createdAt DESC, o.id DESC
    """)
    fun findOlderOrders(customerId: UUID, createdAt: OffsetDateTime, id: UUID, limit: Limit): List<OrdersEntity>
}
