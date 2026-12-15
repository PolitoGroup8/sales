package it.polito.wa2.group8.sales.repositories

import it.polito.wa2.group8.sales.db.entities.HoldEntity
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.OffsetDateTime
import java.util.UUID
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.Lock

interface HoldRepoI : JpaRepository<HoldEntity, UUID> {

    @Query(
        nativeQuery = true,
        value = """
            SELECT *
            FROM holds
            WHERE status = 'ACTIVE'
              AND expires_at <= :now
            ORDER BY expires_at, id
            LIMIT :batchSize
            FOR UPDATE SKIP LOCKED
        """
    )
    fun findExpiredForUpdate(
        @Param("now") now: OffsetDateTime,
        @Param("batchSize") batchSize: Int
    ): List<HoldEntity>

    fun findByIdAndCustomerId(
        id: UUID,
        customerId: UUID
    ): HoldEntity?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
        """
            SELECT h
            FROM HoldEntity h
            WHERE h.id = :holdId
              AND h.customerId = :customerId
        """
    )
    fun findOwnedHoldForUpdate(
        @Param("holdId") holdId: UUID,
        @Param("customerId") customerId: UUID
    ): HoldEntity?
}