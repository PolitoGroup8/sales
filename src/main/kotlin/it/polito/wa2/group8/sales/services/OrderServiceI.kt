package it.polito.wa2.group8.sales.services

import it.polito.wa2.group8.sales.domain.OrderDetails
import it.polito.wa2.group8.sales.domain.OrderPage
import it.polito.wa2.group8.sales.messaging.domain.PaymentFailed
import it.polito.wa2.group8.sales.messaging.domain.PaymentSucceeded
import java.util.UUID

interface OrderServiceI {
    fun getOrder(orderId: UUID, customerId: UUID): OrderDetails

    fun listOrders(customerId: UUID, limit: Int, cursor: UUID?): OrderPage

    fun holdPaymentSucceeded(paymentSucceeded: PaymentSucceeded)

    /** Definitive failure: closes the order and releases its seats at once. */
    fun failPayment(paymentFailed: PaymentFailed)
}
