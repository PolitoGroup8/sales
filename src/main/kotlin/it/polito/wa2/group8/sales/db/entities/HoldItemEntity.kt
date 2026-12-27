package it.polito.wa2.group8.sales.db.entities

import it.polito.wa2.group8.sales.db.BaseEntity
import jakarta.persistence.*

@Entity
@Table(
    name = "hold_items",
    uniqueConstraints = [
        UniqueConstraint(
            name = "uq_hold_items_seat",
            columnNames = ["hold_id", "sales_seat_id"]
        )
    ]
)
class HoldItemEntity(

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(
        name = "hold_id",
        nullable = false,
        updatable = false,
        foreignKey = ForeignKey(name = "fk_hold_items_hold")
    )
    var hold: HoldEntity,

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(
        name = "sales_seat_id",
        nullable = false,
        updatable = false,
        foreignKey = ForeignKey(name = "fk_hold_items_seat")
    )
    var seat: SessionSeatEntity,

    @Column(
        name = "unit_price",
        nullable = false,
        length = 10,
        updatable = false
    )
    var unitPrice: String

) : BaseEntity()