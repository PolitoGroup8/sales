package it.polito.wa2.group8.sales.clients

import it.polito.wa2.group8.sales.correlation.CorrelationId
import it.polito.wa2.group8.sales.domain.OrderPayment
import it.polito.wa2.group8.sales.domain.OrderPrice
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.MediaType
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.core.authority.AuthorityUtils
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService
import org.springframework.security.oauth2.client.endpoint.RestClientClientCredentialsTokenResponseClient
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository
import org.springframework.security.oauth2.client.web.client.OAuth2ClientHttpRequestInterceptor
import org.springframework.security.oauth2.core.OAuth2AuthorizationException
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.client.body
import java.net.http.HttpClient
import java.time.Duration
import java.util.UUID

/**
 * Calls POST /api/v1/payments (payments.yaml), which creates or returns the only payment of an order.
 *
 * Payments accepts only Sales, so the call carries a token of Sales (client credentials) and not the
 * one of the customer, who could otherwise call Payments directly with an amount of their choice.
 */
@Component
class PaymentsClient(
    @Value("\${app.payments.base-url}") baseUrl: String,
    registrations: ClientRegistrationRepository,
    tokens: OAuth2AuthorizedClientService
) {

    private val logger = LoggerFactory.getLogger(PaymentsClient::class.java)

    // For Keycloak too: the customer is waiting for both answers.
    private val requestFactory = JdkClientHttpRequestFactory(
        HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(1))
            .build()
    ).apply { setReadTimeout(Duration.ofSeconds(3)) }

    private val http = RestClient.builder()
        .baseUrl(baseUrl)
        .requestFactory(requestFactory)
        .requestInterceptor(serviceToken(registrations, tokens))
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
            notConfirmed(orderId, ex)
        } catch (ex: OAuth2AuthorizationException) { // no token from Keycloak: Payments was not called
            notConfirmed(orderId, ex)
        }

    private fun notConfirmed(orderId: UUID, ex: Exception): OrderPayment? {
        logger.error("Payments did not confirm the payment of orderId={}", orderId, ex)
        return null
    }

    /** Adds the token of Sales to every call: asked to Keycloak once, then reused until it expires. */
    private fun serviceToken(
        registrations: ClientRegistrationRepository,
        tokens: OAuth2AuthorizedClientService
    ): OAuth2ClientHttpRequestInterceptor {
        val keycloak = RestClientClientCredentialsTokenResponseClient().apply {
            setRestClient(
                RestClient.builder()
                    .requestFactory(requestFactory)
                    .configureMessageConverters {
                        it.registerDefaults().addCustomConverter(OAuth2AccessTokenResponseHttpMessageConverter())
                    }
                    .defaultStatusHandler(OAuth2ErrorResponseErrorHandler())
                    .build()
            )
        }
        val manager = AuthorizedClientServiceOAuth2AuthorizedClientManager(registrations, tokens).apply {
            setAuthorizedClientProvider(
                OAuth2AuthorizedClientProviderBuilder.builder()
                    .clientCredentials { it.accessTokenResponseClient(keycloak) }
                    .build()
            )
        }
        // By default the token is kept under the name of the user of the request: one for each customer.
        val sales = AnonymousAuthenticationToken(SERVICE, SERVICE, AuthorityUtils.createAuthorityList(SERVICE))

        return OAuth2ClientHttpRequestInterceptor(manager).apply {
            setClientRegistrationIdResolver { SERVICE }
            setPrincipalResolver { sales }
            // A token refused by Payments is thrown away: the next attempt asks for a new one.
            setAuthorizationFailureHandler(OAuth2ClientHttpRequestInterceptor.authorizationFailureHandler(tokens))
        }
    }

    private data class PaymentRequest(val orderId: UUID, val amount: OrderPrice)

    private companion object {
        /** The client of Sales in Keycloak, and its registration in application.yaml. */
        const val SERVICE = "sales-service"
    }
}
