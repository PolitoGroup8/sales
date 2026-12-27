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

    @Query(
        nativeQuery = true,
        value = """
        SELECT s.*
        FROM session_seats s
        JOIN hold_items i
            ON i.sales_seat_id = s.id
        WHERE i.hold_id IN (:holdIds)
        ORDER BY s.id
        FOR UPDATE OF s
    """
    )
    fun findSeatsByHoldIdsForUpdate(
        @Param("holdIds") holdIds: Collection<UUID>
    ): List<SessionSeatEntity>

    @Query(
        nativeQuery = true,
        value = """
        SELECT s.*
        FROM session_seats s
        JOIN order_items i
            ON i.sales_seat_id = s.id
        WHERE i.sales_order_id IN (:orderIds)
        ORDER BY s.id
        FOR UPDATE OF s
    """
    )
    fun findSeatsByOrderIdsForUpdate(
        @Param("orderIds") orderIds: Collection<UUID>
    ): List<SessionSeatEntity>

    @Query(
        """
    SELECT s
    FROM SessionSeatEntity s
    JOIN FETCH s.salesSession
    WHERE s.salesSession.catalogSessionId = :sessionId
    ORDER BY s.catalogSectorName,
             s.catalogSeatLabel,
             s.catalogSeatId
    """
    )
    fun findAvailabilityByCatalogSessionId(
        @Param("sessionId") sessionId: UUID
    ): List<SessionSeatEntity>
}