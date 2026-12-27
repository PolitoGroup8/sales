package it.polito.wa2.group8.sales.exceptions

import java.util.UUID

/**
 * Thrown when an order referenced by an operation or event does not exist.
 */
class OrderNotFoundException(
    val orderId: UUID,
    val paymentId: UUID? = null
) : RuntimeException(
    if (paymentId != null) {
        "Order not found for orderId=$orderId, paymentId=$paymentId"
    } else {
        "Order not found for orderId=$orderId"
    }
)

/**
 * Thrown when an order is in an inconsistent or unexpected data state.
 */
class OrderDataAnomalyException(
    val orderId: UUID,
    reason: String
) : RuntimeException("Data anomaly for orderId=$orderId: $reason")

/** Thrown when a payment is requested for an order that expired or already has a final outcome. */
class OrderNotPayableException(
    val orderId: UUID
) : RuntimeException("Order not payable: $orderId")

class HoldExpiredException(
    val holdId: UUID
) : RuntimeException(
    "Hold expired: $holdId"
)

class HoldReleasedException(
    val holdId: UUID
) : RuntimeException(
    "Hold already released: $holdId"
)

class IdempotencyKeyReuseException :
    RuntimeException(
        "Idempotency key already used with different data"
    )

class OrderCreationInProgressException :
    RuntimeException(
        "Order creation already in progress"
    )

class InvalidOrderRequestException(val errors: Map<String, String>) :
    RuntimeException("Invalid order fields: ${errors.keys.joinToString()}") {
    constructor(field: String, message: String) : this(mapOf(field to message))
}
