package it.polito.wa2.group8.sales.controller

import com.sun.net.httpserver.HttpServer
import it.polito.wa2.group8.sales.HoldIntegrationTestBase
import it.polito.wa2.group8.sales.clients.PaymentsClient
import it.polito.wa2.group8.sales.correlation.CorrelationId
import it.polito.wa2.group8.sales.domain.Currency
import it.polito.wa2.group8.sales.domain.CustomerContact
import it.polito.wa2.group8.sales.domain.OrderCreationRequest
import it.polito.wa2.group8.sales.domain.OrderPrice
import it.polito.wa2.group8.sales.domain.types.Amount
import it.polito.wa2.group8.sales.messaging.consumer.PaymentsEventConsumer
import it.polito.wa2.group8.sales.messaging.domain.Money
import it.polito.wa2.group8.sales.messaging.dto.RabbitEventDTO
import it.polito.wa2.group8.sales.messaging.service.PaymentsEventHandlerI
import it.polito.wa2.group8.sales.security.TestTokens
import it.polito.wa2.group8.sales.services.HoldServiceI
import it.polito.wa2.group8.sales.services.OrderCreationServiceI
import it.polito.wa2.group8.sales.services.impl.OrderExpirationService
import it.polito.wa2.group8.sales.unit.TestFixtures.paymentSucceededEvent
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import org.junit.jupiter.api.Assertions.assertThrows

/** Payment start and order expiration, which compete for the same orders. Payments is a stub HTTP server. */
class OrderPaymentIntegrationTest : HoldIntegrationTestBase() {

    companion object {
        /** What the stub does with (request body, correlation ID): returns status and body. */
        @Volatile
        private var answer: (String, String?) -> Pair<Int, String> = { _, _ -> 503 to "{}" }

        /** The Authorization header of every request received by the stub. */
        private val authorizations = CopyOnWriteArrayList<String?>()

        private val payments = HttpServer.create(InetSocketAddress("localhost", 0), 0).apply {
            createContext("/api/v1/payments") { exchange ->
                authorizations += exchange.requestHeaders.getFirst("Authorization")
                val (status, body) = answer(
                    exchange.requestBody.readAllBytes().decodeToString(),
                    exchange.requestHeaders.getFirst(CorrelationId.HEADER)
                )
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(status, body.toByteArray().size.toLong())
                exchange.responseBody.use { it.write(body.toByteArray()) }
            }
            start()
        }

        @DynamicPropertySource
        @JvmStatic
        fun paymentsUrl(registry: DynamicPropertyRegistry) {
            registry.add("app.payments.base-url") { "http://localhost:${payments.address.port}" }
        }

        /** Every token given by the stub is different: service-token-1, service-token-2... */
        private val tokensGiven = AtomicInteger()
        private val tokenRequests = CopyOnWriteArrayList<Pair<String?, String>>()

        /** What the stub of Keycloak does before giving the token: returns the status. */
        @Volatile
        private var keycloakStatus: () -> Int = { 200 }

        private val keycloak = HttpServer.create(InetSocketAddress("localhost", 0), 0).apply {
            createContext("/token") { exchange ->
                tokenRequests += exchange.requestHeaders.getFirst("Authorization") to
                        exchange.requestBody.readAllBytes().decodeToString()
                val status = keycloakStatus()
                val body = if (status != 200) "{}" else
                    """{"access_token":"service-token-${tokensGiven.incrementAndGet()}","token_type":"Bearer","expires_in":300}"""
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(status, body.toByteArray().size.toLong())
                exchange.responseBody.use { it.write(body.toByteArray()) }
            }
            start()
        }

        @DynamicPropertySource
        @JvmStatic
        fun tokenUrl(registry: DynamicPropertyRegistry) {
            registry.add("spring.security.oauth2.client.provider.keycloak.token-uri") {
                "http://localhost:${keycloak.address.port}/token"
            }
        }
    }

    @LocalServerPort
    private var port = 0

    @Autowired lateinit var holds: HoldServiceI
    @Autowired lateinit var creation: OrderCreationServiceI
    @Autowired lateinit var expiration: OrderExpirationService
    @Autowired lateinit var consumer: PaymentsEventConsumer
    @Autowired lateinit var events: PaymentsEventHandlerI
    @Autowired lateinit var transaction: TransactionTemplate
    @Autowired lateinit var json: ObjectMapper
    @Autowired lateinit var serviceTokens: OAuth2AuthorizedClientService
    @Autowired lateinit var paymentsClient: PaymentsClient

    private val customer = UUID.randomUUID()
    private val paymentId = UUID.randomUUID()
    private val eventId = UUID.randomUUID()
    private lateinit var order: UUID

    @BeforeEach
    fun createOrder() {
        val hold = holds.createHold(catalogSessionId, customer, listOf(catalogSeatId))
        order = creation.createOrder(
            customer, "checkout-1", OrderCreationRequest(hold, CustomerContact("anna@example.test"))
        ).orderId
        answer = { _, _ -> 201 to payment() }
        keycloakStatus = { 200 }
        serviceTokens.removeAuthorizedClient("sales-service", "sales-service")
        tokenRequests.clear()
        authorizations.clear()
    }

    @AfterEach
    fun cleanPayment() {
        jdbc.update("DELETE FROM order_payments WHERE sales_order_id = ?", order)
        jdbc.update("DELETE FROM incoming_messages WHERE external_message_id = ?", eventId)
        jdbc.update("DELETE FROM outgoing_messages WHERE payload->'data'->>'orderId' = ?", order.toString())
    }

    private fun payment(status: String = "PENDING", url: String? = "https://psp.example.com/checkout/1") = """
        {"paymentId":"$paymentId","orderId":"$order","amount":{"amount":"50.00","currency":"EUR"},
         "status":"$status","paymentDeadline":"2026-11-20T18:46:12Z",
         "paymentUrl":${url?.let { "\"$it\"" }},"createdAt":"2026-11-20T18:31:12Z"}
    """

    private fun pay(owner: UUID = customer): HttpResponse<String> = HttpClient.newHttpClient().send(
        HttpRequest.newBuilder(URI("http://localhost:$port/api/v1/orders/$order/payments"))
            .POST(HttpRequest.BodyPublishers.noBody())
            .header("Authorization", "Bearer ${TestTokens.token("CUSTOMER", owner)}")
            .header(CorrelationId.HEADER, "pay-1")
            .build(),
        HttpResponse.BodyHandlers.ofString()
    )

    private fun HttpResponse<String>.json(): JsonNode = json.readTree(body())

    private fun passDeadline() =
        jdbc.update("UPDATE orders SET expires_at = now() - interval '1 second' WHERE id = ?", order)

    private fun orderStatus() = text("SELECT status FROM orders WHERE id = ?", order)
    private fun seatStatus() = text("SELECT status FROM session_seats WHERE catalog_seat_id = ?", catalogSeatId)
    private fun text(sql: String, id: UUID) = jdbc.queryForObject(sql, String::class.java, id)
    private fun links() =
        jdbc.queryForObject("SELECT count(*) FROM order_payments WHERE sales_order_id = ?", Long::class.java, order)

    private fun requested() =
        jdbc.queryForObject("SELECT payment_requested_at IS NOT NULL FROM orders WHERE id = ?", Boolean::class.java, order)!!

    @Test
    fun `starting twice sends the stored total and recovers the same payment`() {
        val received = mutableListOf<Pair<JsonNode, String?>>()
        var requestedBeforeCall = false
        answer = { body, correlationId ->
            received += json.readTree(body) to correlationId
            requestedBeforeCall = requested()
            200 to payment()
        }

        repeat(2) {
            val response = pay()
            assertEquals(200, response.statusCode(), response.body())
            assertEquals("no-store", response.headers().firstValue("Cache-Control").get())
            assertEquals("PENDING_PAYMENT", response.json()["status"].asString())
            assertEquals(paymentId.toString(), response.json()["payment"]["paymentId"].asString())
            assertEquals("https://psp.example.com/checkout/1", response.json()["payment"]["paymentUrl"].asString())
        }

        assertTrue(requestedBeforeCall)
        assertEquals(1L, links())
        assertEquals(2, received.size)
        for ((body, correlationId) in received) {
            assertEquals(json.readTree("""{"orderId":"$order","amount":{"amount":"50.00","currency":"EUR"}}"""), body)
            assertEquals("pay-1", correlationId)
        }
    }

    @ParameterizedTest
    @ValueSource(ints = [404, 409, 503])
    fun `if Payments does not confirm the order stays reserved and can be retried after the deadline`(status: Int) {
        answer = { _, _ -> status to "{}" }

        val response = pay()

        assertEquals(202, response.statusCode(), response.body())
        assertEquals("/api/v1/orders/$order", response.headers().firstValue("Location").get())
        assertEquals("2", response.headers().firstValue("Retry-After").get())
        assertTrue(response.json()["payment"].isNull)

        passDeadline()
        assertEquals(0, expiration.expireBatch())
        assertEquals("PENDING_PAYMENT", orderStatus())
        assertEquals("HELD", seatStatus())

        answer = { _, _ -> 200 to payment() }
        assertEquals(200, pay().statusCode())
    }

    @Test
    fun `a slow answer is cut off without failing the order`() {
        answer = { _, _ -> Thread.sleep(4_000); 201 to payment() }
        assertEquals(202, pay().statusCode())
        assertEquals("PENDING_PAYMENT", orderStatus())
        assertTrue(requested())
    }

    @Test
    fun `Payments receives the token of Sales, asked once for all the customers`() {
        assertEquals(200, pay().statusCode())
        assertNotNull(paymentsClient.createOrRecover(order, OrderPrice("50.00", "EUR"))) // not from the customer

        assertEquals(List(2) { "Bearer service-token-${tokensGiven.get()}" }, authorizations)
        val (credentials, form) = tokenRequests.single()
        assertEquals("Basic " + Base64.getEncoder().encodeToString("sales-service:test-secret".toByteArray()), credentials)
        assertTrue("grant_type=client_credentials" in form, form)
    }

    @Test
    fun `a token refused by Payments is replaced at the next attempt`() {
        answer = { _, _ -> 401 to "{}" }
        assertEquals(202, pay().statusCode())

        answer = { _, _ -> 200 to payment() }
        assertEquals(200, pay().statusCode())
        assertEquals(2, authorizations.distinct().size, authorizations.toString())
    }

    @ParameterizedTest
    @ValueSource(strings = ["error", "wrong secret", "too slow"])
    fun `without a token Payments is not called and the payment can be retried`(problem: String) {
        keycloakStatus = when (problem) {
            "error" -> { { 503 } }
            "wrong secret" -> { { 401 } }
            else -> { { Thread.sleep(4_000); 200 } }
        }
        assertEquals(202, pay().statusCode())
        assertEquals("PENDING_PAYMENT", orderStatus())
        assertEquals(emptyList<String?>(), authorizations)

        keycloakStatus = { 200 }
        assertEquals(200, pay().statusCode())
    }

    @Test
    fun `a payment still being prepared is accepted with its reference`() {
        answer = { _, _ -> 202 to payment("UNCERTAIN", null) }
        val response = pay()
        assertEquals(202, response.statusCode())
        assertEquals("UNCERTAIN", response.json()["payment"]["status"].asString())
        assertTrue(response.json()["payment"]["paymentUrl"].isNull)
        assertEquals(1L, links())
    }

    @Test
    fun `another customer's order is not found and is not marked`() {
        assertEquals(404, pay(UUID.randomUUID()).statusCode())
        assertFalse(requested())
    }

    @Test
    fun `an order past the deadline is not payable even before the job runs`() {
        passDeadline()
        val response = pay()
        assertEquals(409, response.statusCode())
        assertEquals("order-not-payable", response.json()["code"].asString())
        assertFalse(requested())
    }

    @ParameterizedTest
    @ValueSource(strings = ["PAID", "PAYMENT_FAILED", "EXPIRED", "CANCELLED"])
    fun `an order with a final status is not payable`(status: String) {
        jdbc.update("UPDATE orders SET status = ? WHERE id = ?", status, order)
        assertEquals(409, pay().statusCode())
    }

    @Test
    fun `an order whose payment was never requested expires and its seat can be held again`() {
        assertEquals(0, expiration.expireBatch())
        passDeadline()

        assertEquals(1, expiration.expireBatch())

        assertEquals("EXPIRED", orderStatus())
        assertEquals("FREE", seatStatus())
        assertEquals(0, expiration.expireBatch())
        holds.createHold(catalogSessionId, UUID.randomUUID(), listOf(catalogSeatId))
    }

    @Test
    fun `the job skips an order that another transaction is changing`() {
        passDeadline()
        transaction.executeWithoutResult {
            jdbc.queryForList("SELECT id FROM orders WHERE id = ? FOR UPDATE", order)
            assertEquals(0, CompletableFuture.supplyAsync { expiration.expireBatch() }.get(10, TimeUnit.SECONDS))
        }
        assertEquals("PENDING_PAYMENT", orderStatus())
    }

    @Test
    fun `a payment event waits for a concurrent expiration and does not revive the order`() {
        val event = transaction.execute {
            jdbc.update("UPDATE orders SET status = 'EXPIRED' WHERE id = ?", order)
            jdbc.update("UPDATE session_seats SET status = 'FREE' WHERE catalog_seat_id = ?", catalogSeatId)
            CompletableFuture.runAsync { events.handlePaymentSuccess(paymentSucceededEvent(eventId, order, paymentId)) }
                .also { assertThrows(TimeoutException::class.java) { it.get(500, TimeUnit.MILLISECONDS) } }
        }!!
        event.get(10, TimeUnit.SECONDS)

        assertEquals("EXPIRED", orderStatus())
        assertEquals("FREE", seatStatus())
        assertEquals(0L, links())
    }

    @Test
    fun `the payment event confirms an order whose payment is already linked`() {
        assertEquals(200, pay().statusCode())
        events.handlePaymentSuccess(paymentSucceededEvent(eventId, order, paymentId))
        assertEquals("PAID", orderStatus())
        assertEquals("SOLD", seatStatus())
        assertEquals(1L, links())
    }

    @Test
    fun `the payment event can arrive before the answer of Payments`() {
        answer = { _, _ ->
            events.handlePaymentSuccess(paymentSucceededEvent(eventId, order, paymentId))
            200 to payment("SUCCEEDED", null)
        }
        val response = pay()
        assertEquals(200, response.statusCode(), response.body())
        assertEquals("PAID", response.json()["status"].asString())
        assertEquals(1L, links())
    }

    private fun succeeded(
        payment: UUID = paymentId, amount: String = "50.00", currency: Currency = Currency.EUR
    ) = paymentSucceededEvent(eventId, order, payment).let {
        it.copy(payload = it.payload.copy(amount = Money(currency, Amount(amount))))
    }

    /** Nothing changes, but the event stays in the inbox for the investigation. */
    private fun assertNotApplied(expectedLinks: Long) {
        assertEquals("PENDING_PAYMENT", orderStatus())
        assertEquals("HELD", seatStatus())
        assertEquals(expectedLinks, links())
        assertEquals(1L, jdbc.queryForObject(
            "SELECT count(*) FROM incoming_messages WHERE external_message_id = ?", Long::class.java, eventId
        ))
        assertEquals(0L, jdbc.queryForObject(
            "SELECT count(*) FROM outgoing_messages WHERE payload->'data'->>'orderId' = ?",
            Long::class.java, order.toString()
        ))
    }

    @ParameterizedTest
    @CsvSource("49.99, EUR", "50.01, EUR", "50.00, USD")
    fun `a payment with another amount or currency is recorded but not applied`(amount: String, currency: Currency) {
        pay()
        events.handlePaymentSuccess(succeeded(amount = amount, currency = currency))
        assertNotApplied(expectedLinks = 1)
    }

    @Test
    fun `a payment other than the registered one is recorded but not applied`() {
        pay()
        events.handlePaymentSuccess(succeeded(payment = UUID.randomUUID()))
        assertNotApplied(expectedLinks = 1)
    }

    @Test
    fun `a payment for an order that never asked to pay is recorded but not applied`() {
        events.handlePaymentSuccess(succeeded())
        assertNotApplied(expectedLinks = 0)
    }

    @Test
    fun `a payment registered for another order is recorded but not applied`() {
        val hold = holds.createHold(catalogSessionId, customer, listOf(insertSeat("A2")))
        val other = creation.createOrder(
            customer, "checkout-2", OrderCreationRequest(hold, CustomerContact("anna@example.test"))
        ).orderId
        jdbc.update("UPDATE orders SET payment_requested_at = now() WHERE id = ?", order)
        jdbc.update("INSERT INTO order_payments (sales_order_id, payments_payment_id) VALUES (?, ?)", other, paymentId)
        try {
            events.handlePaymentSuccess(succeeded())
            assertNotApplied(expectedLinks = 0)
        } finally {
            jdbc.update("DELETE FROM order_payments WHERE sales_order_id = ?", other)
        }
    }

    @Test
    fun `a payment is applied even if the answer of Payments was lost`() {
        answer = { _, _ -> 503 to "{}" }
        assertEquals(202, pay().statusCode())
        events.handlePaymentSuccess(succeeded(amount = "50.0"))
        assertEquals("PAID", orderStatus())
        assertEquals("SOLD", seatStatus())
        assertEquals(1L, links())
    }

    /** From the JSON on the queue, so that the type mapping is tested too. */
    private fun failPayment(payment: UUID = paymentId, event: UUID = eventId) = consumer.consume(
        json.readValue(
            """
            {"eventId":"$event","type":"PAYMENT_FAILED","occurredAt":"2026-11-20T18:57:10Z","message":"Payment failed",
             "payload":{"orderId":"$order","paymentId":"$payment","reason":"CANCELED_AFTER_DEADLINE"}}
            """, RabbitEventDTO::class.java
        )
    )

    @Test
    fun `a definitive failure closes the order and releases all its seats before the hold deadline`() {
        val second = insertSeat("A2")
        val hold = holds.createHold(catalogSessionId, customer, listOf(second))
        // Two seats in the same order: moves the item of A2 into it.
        jdbc.update("""
            INSERT INTO order_items (sales_order_id, sales_seat_id, sales_seat_label, sales_unit_price, sales_currency)
            SELECT ?, id, 'A2', '50.00', 'EUR' FROM session_seats WHERE catalog_seat_id = ?
        """, order, second)
        jdbc.update("UPDATE holds SET status = 'CONVERTED' WHERE id = ?", hold)
        pay()

        repeat(2) { failPayment() }

        assertEquals("PAYMENT_FAILED", orderStatus())
        assertEquals("FREE", seatStatus())
        assertEquals("FREE", text("SELECT status FROM session_seats WHERE catalog_seat_id = ?", second))
        assertEquals(1L, links())
        assertEquals(0L, jdbc.queryForObject(
            "SELECT count(*) FROM outgoing_messages WHERE payload->'data'->>'orderId' = ?",
            Long::class.java, order.toString()
        ))
        assertEquals(409, pay().statusCode())
        holds.createHold(catalogSessionId, UUID.randomUUID(), listOf(catalogSeatId, second))
    }

    @Test
    fun `a failure is applied even if the answer of Payments was lost`() {
        answer = { _, _ -> 503 to "{}" }
        pay()
        failPayment()
        assertEquals("PAYMENT_FAILED", orderStatus())
        assertEquals("FREE", seatStatus())
        assertEquals(1L, links())
    }

    @Test
    fun `a failure of another payment or of an order that never asked to pay is recorded but not applied`() {
        failPayment()
        assertNotApplied(expectedLinks = 0)
        jdbc.update("DELETE FROM incoming_messages WHERE external_message_id = ?", eventId)
        pay()
        failPayment(payment = UUID.randomUUID())
        assertNotApplied(expectedLinks = 1)
    }

    @Test
    fun `a late failure does not release seats already sold`() {
        pay()
        events.handlePaymentSuccess(succeeded())
        val late = UUID.randomUUID()
        try {
            failPayment(event = late)
            assertEquals("PAID", orderStatus())
            assertEquals("SOLD", seatStatus())
        } finally {
            jdbc.update("DELETE FROM incoming_messages WHERE external_message_id = ?", late)
        }
    }

    @Test
    fun `a late failure does not touch seats already held by another customer`() {
        pay()
        failPayment()
        holds.createHold(catalogSessionId, UUID.randomUUID(), listOf(catalogSeatId))
        val late = UUID.randomUUID()
        try {
            failPayment(event = late)
            assertEquals("HELD", seatStatus())
        } finally {
            jdbc.update("DELETE FROM incoming_messages WHERE external_message_id = ?", late)
        }
    }

    @Test
    fun `when success and failure compete only one of them decides order and seat`() {
        pay()
        val failure = UUID.randomUUID()
        try {
            CompletableFuture.allOf(
                CompletableFuture.runAsync { events.handlePaymentSuccess(succeeded()) },
                CompletableFuture.runAsync { failPayment(event = failure) }
            ).get(10, TimeUnit.SECONDS)
            assertTrue((orderStatus() to seatStatus()) in setOf("PAID" to "SOLD", "PAYMENT_FAILED" to "FREE"))
        } finally {
            jdbc.update("DELETE FROM incoming_messages WHERE external_message_id = ?", failure)
        }
    }
}
