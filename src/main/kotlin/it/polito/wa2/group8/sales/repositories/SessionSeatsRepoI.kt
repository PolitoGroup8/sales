package it.polito.wa2.group8.sales.repositories

import it.polito.wa2.group8.sales.db.entities.SessionSeatEntity
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.UUID

interface SessionSeatsRepoI : JpaRepository<SessionSeatEntity, UUID>{

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
        SELECT s
        FROM SessionSeatEntity s
        WHERE s.salesSession.id = :sessionId
          AND s.catalogSeatId IN :seatIds
        ORDER BY s.id
    """)
    fun findSeatsForUpdate(
        @Param("sessionId") sessionId: UUID,
        @Param("seatIds") seatIds: Collection<UUID>
    ): List<SessionSeatEntity>
}