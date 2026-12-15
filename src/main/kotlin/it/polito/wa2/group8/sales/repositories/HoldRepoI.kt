package it.polito.wa2.group8.sales.repositories

import it.polito.wa2.group8.sales.db.entities.HoldEntity
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.OffsetDateTime
import java.util.UUID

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
}