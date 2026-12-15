package it.polito.wa2.group8.sales.services

import it.polito.wa2.group8.sales.domain.OrderCreationRequest
import it.polito.wa2.group8.sales.domain.OrderCreationResult
import java.util.UUID

interface OrderCreationServiceI {

    fun createOrder(
        customerId: UUID,
        idempotencyKey: String,
        request: OrderCreationRequest
    ): OrderCreationResult
}