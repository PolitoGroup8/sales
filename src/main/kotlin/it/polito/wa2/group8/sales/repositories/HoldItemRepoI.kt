package it.polito.wa2.group8.sales.repositories

import it.polito.wa2.group8.sales.db.entities.HoldItemEntity
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID
import org.springframework.data.jpa.repository.EntityGraph

interface HoldItemRepoI : JpaRepository<HoldItemEntity, UUID> {
    @EntityGraph(attributePaths = ["seat"])
    fun findAllByHoldId(
        holdId: UUID
    ): List<HoldItemEntity>
}