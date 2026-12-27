package it.polito.wa2.group8.sales.services

import it.polito.wa2.group8.sales.domain.OrderDetails
import it.polito.wa2.group8.sales.messaging.domain.PaymentSucceeded
import java.util.UUID

interface OrderServiceI {
    fun getOrder(orderId: UUID, customerId: UUID): OrderDetails

    fun holdPaymentSucceeded(paymentSucceeded: PaymentSucceeded)
}
