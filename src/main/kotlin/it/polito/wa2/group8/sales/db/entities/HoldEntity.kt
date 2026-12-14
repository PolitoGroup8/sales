package it.polito.wa2.group8.sales.db.entities

import it.polito.wa2.group8.sales.db.BaseEntity
import it.polito.wa2.group8.sales.domain.HoldStatus
import jakarta.persistence.*
import java.time.OffsetDateTime
import java.util.UUID

@Entity
@Table(name = "holds")
class HoldEntity(

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(
        name = "sales_session_id",
        nullable = false,
        updatable = false,
        foreignKey = ForeignKey(name = "fk_holds_sales_session")
    )
    var salesSession: SalesSessionEntity,

    @Column(name = "customer_id", nullable = false, updatable = false)
    var customerId: UUID,

    @Column(name = "total_amount", nullable = false, length = 10)
    var totalAmount: String,

    @Column(name = "currency", nullable = false, length = 3)
    var currency: String = "EUR",

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    var status: HoldStatus = HoldStatus.ACTIVE,

    @Column(name = "created_at", nullable = false, updatable = false)
    var createdAt: OffsetDateTime,

    @Column(name = "expires_at", nullable = false, updatable = false)
    var expiresAt: OffsetDateTime

) : BaseEntity()