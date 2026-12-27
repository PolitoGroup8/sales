package it.polito.wa2.group8.sales.services.impl

import it.polito.wa2.group8.sales.clients.PaymentsClient
import it.polito.wa2.group8.sales.db.entities.OrderPaymentsEntity
import it.polito.wa2.group8.sales.db.entities.OrdersEntity
import it.polito.wa2.group8.sales.domain.OrderDetails
import it.polito.wa2.group8.sales.domain.OrderPaymentStart
import it.polito.wa2.group8.sales.domain.OrderStatus
import it.polito.wa2.group8.sales.exceptions.OrderNotFoundException
import it.polito.wa2.group8.sales.exceptions.OrderNotPayableException
import it.polito.wa2.group8.sales.mapper.toDetails
import it.polito.wa2.group8.sales.repositories.OrderItemsRepoI
import it.polito.wa2.group8.sales.repositories.OrderPaymentsRepoI
import it.polito.wa2.group8.sales.repositories.OrdersRepoI
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.OffsetDateTime
import java.util.UUID

@Service
class OrderPaymentService(
    private val ordersRepo: OrdersRepoI,
    private val orderItemsRepo: OrderItemsRepoI,
    private val orderPaymentsRepo: OrderPaymentsRepoI,
    private val payments: PaymentsClient,
    private val transaction: TransactionTemplate,
    private val clock: Clock
) {

    /** Not @Transactional: no lock or connection may be held while waiting for Payments. */
    fun startPayment(orderId: UUID, customerId: UUID): OrderPaymentStart {
        // Committed before the call: if the answer is lost, the order must not expire.
        val requested = transaction.execute { requestPayment(orderId, customerId) }

        val payment = payments.createOrRecover(orderId, requested.total)
            ?: return OrderPaymentStart(requested, null)

        val current = transaction.execute { linkPayment(orderId, customerId, payment.paymentId) }
        return OrderPaymentStart(current, payment)
    }

    private fun requestPayment(orderId: UUID, customerId: UUID): OrderDetails {
        val order = lockOwned(orderId, customerId)
        if (order.status != OrderStatus.PENDING_PAYMENT.name) throw OrderNotPayableException(orderId)

        // The deadline limits only the first request: later ones recover the same payment.
        if (order.paymentRequestedAt == null) {
            val now = OffsetDateTime.now(clock)
            if (!now.isBefore(order.expiresAt)) throw OrderNotPayableException(orderId)
            order.paymentRequestedAt = now
            order.updatedAt = now
        }
        return details(order)
    }

    private fun linkPayment(orderId: UUID, customerId: UUID, paymentId: UUID): OrderDetails {
        // The same lock as the payment event, which may arrive first and link the payment itself.
        val order = lockOwned(orderId, customerId)
        if (!orderPaymentsRepo.existsByPaymentsPaymentId(paymentId)) {
            orderPaymentsRepo.save(OrderPaymentsEntity(order = order, paymentsPaymentId = paymentId))
        }
        return details(order)
    }

    private fun lockOwned(orderId: UUID, customerId: UUID): OrdersEntity =
        ordersRepo.findByIdForUpdate(orderId)?.takeIf { it.customerId == customerId }
            ?: throw OrderNotFoundException(orderId)

    private fun details(order: OrdersEntity) =
        order.toDetails(orderItemsRepo.findAllWithSeatByOrderId(requireNotNull(order.id)))
}
