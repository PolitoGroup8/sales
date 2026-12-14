package it.polito.wa2.group8.sales.domain

enum class HoldStatus{
    ACTIVE,
    EXPIRED, // 10 minutes elapsed without confirmation
    RELEASED, // the user deleted the reservation
    CONVERTED // the user confirmed the reservation and created an order
}