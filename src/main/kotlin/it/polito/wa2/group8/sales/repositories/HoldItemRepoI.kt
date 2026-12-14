package it.polito.wa2.group8.sales.repositories

import it.polito.wa2.group8.sales.db.entities.HoldItemEntity
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface HoldItemRepoI : JpaRepository<HoldItemEntity, UUID> {
    fun findAllByHoldId(holdId: UUID): List<HoldItemEntity>
}