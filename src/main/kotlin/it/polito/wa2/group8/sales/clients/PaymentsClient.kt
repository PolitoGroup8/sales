package it.polito.wa2.group8.sales.clients

import it.polito.wa2.group8.sales.correlation.CorrelationId
import it.polito.wa2.group8.sales.domain.OrderPayment
import it.polito.wa2.group8.sales.domain.OrderPrice
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.MediaType
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.client.body
import java.net.http.HttpClient
import java.time.Duration
import java.util.UUID

/** Calls POST /api/v1/payments (payments.yaml), which creates or returns the only payment of an order. */
@Component
class PaymentsClient(
    @Value("\${app.payments.base-url}") baseUrl: String
) {

    private val logger = LoggerFactory.getLogger(PaymentsClient::class.java)

    // ponytail: no service token, Keycloak has no client for Sales yet. Add it when Payments requires it.
    private val http = RestClient.builder()
        .baseUrl(baseUrl)
        .requestFactory(
            JdkClientHttpRequestFactory(
                HttpClient.newBuilder()
                    .version(HttpClient.Version.HTTP_1_1)
                    .connectTimeout(Duration.ofSeconds(1))
                    .build()
            ).apply { setReadTimeout(Duration.ofSeconds(3)) }
        )
        .build()

    /** Null if Payments did not confirm. The payment may exist anyway, so this is not a failure. */
    fun createOrRecover(orderId: UUID, amount: OrderPrice): OrderPayment? =
        try {
            http.post()
                .uri("/api/v1/payments")
                .header(CorrelationId.HEADER, CorrelationId.current())
                .contentType(MediaType.APPLICATION_JSON)
                .body(PaymentRequest(orderId, amount))
                .retrieve()
                .body<OrderPayment>()
        } catch (ex: RestClientException) {
            logger.error("Payments did not confirm the payment of orderId={}", orderId, ex)
            null
        }

    private data class PaymentRequest(val orderId: UUID, val amount: OrderPrice)
}
