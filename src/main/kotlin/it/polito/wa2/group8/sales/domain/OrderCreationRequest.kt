package it.polito.wa2.group8.sales.domain

import java.util.UUID

data class OrderCreationRequest(
    val holdId: UUID,
    val customerContact: CustomerContact
)

data class CustomerContact(
    val email: String,
    val name: String? = null
)