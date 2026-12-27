package it.polito.wa2.group8.sales.controller

import it.polito.wa2.group8.sales.HoldIntegrationTestBase
import it.polito.wa2.group8.sales.correlation.CorrelationId
import it.polito.wa2.group8.sales.correlation.CorrelationIdFilter
import it.polito.wa2.group8.sales.domain.CustomerContact
import it.polito.wa2.group8.sales.domain.OrderCreationRequest
import it.polito.wa2.group8.sales.messaging.service.PaymentsEventHandlerI
import it.polito.wa2.group8.sales.repositories.OrderIdempotencyRepository
import it.polito.wa2.group8.sales.security.TestTokens
import it.polito.wa2.group8.sales.services.HoldServiceI
import it.polito.wa2.group8.sales.services.OrderCreationServiceI
import it.polito.wa2.group8.sales.unit.TestFixtures.paymentSucceededEvent
import org.hamcrest.Matchers.containsInAnyOrder
import org.hamcrest.Matchers.equalTo
import org.hamcrest.Matchers.everyItem
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.security.web.FilterChainProxy
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.test.web.servlet.setup.DefaultMockMvcBuilder
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.context.WebApplicationContext
import tools.jackson.databind.ObjectMapper
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

class OrderControllerIntegrationTest : HoldIntegrationTestBase() {

    @Autowired lateinit var context: WebApplicationContext
    @Autowired lateinit var security: FilterChainProxy
    @Autowired lateinit var correlation: CorrelationIdFilter
    @Autowired lateinit var holds: HoldServiceI
    @Autowired lateinit var creation: OrderCreationServiceI
    @Autowired lateinit var payments: PaymentsEventHandlerI
    @Autowired lateinit var json: ObjectMapper
    @Autowired lateinit var transaction: TransactionTemplate
    @Autowired lateinit var keys: OrderIdempotencyRepository

    private lateinit var mvc: MockMvc
    private val customer = UUID.randomUUID()
    private val eventId = UUID.randomUUID()
    private val paymentId = UUID.randomUUID()

    @BeforeEach
    fun setupMvc() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
            .addFilters<DefaultMockMvcBuilder>(correlation, security)
            .build()
    }

    @AfterEach
    fun cleanPayment() {
        jdbc.update("DELETE FROM incoming_messages WHERE external_message_id = ?", eventId)
        jdbc.update("DELETE FROM order_payments WHERE payments_payment_id = ?", paymentId)
        jdbc.update(
            "DELETE FROM outgoing_messages WHERE payload->'data'->>'customerId' = ?",
            customer.toString()
        )
    }

    private fun createOrder(seats: List<UUID> = listOf(catalogSeatId)): UUID {
        val hold = holds.createHold(catalogSessionId, customer, seats)
        return creation.createOrder(
            customer, UUID.randomUUID().toString(),
            OrderCreationRequest(hold, CustomerContact("anna@example.test", "Anna"))
        ).orderId
    }

    private fun read(id: Any, bearer: String = TestTokens.token("CUSTOMER", customer)) = mvc.perform(
        get("/api/v1/orders/{id}", id)
            .header(CorrelationId.HEADER, "order-lookup")
            .header("Authorization", "Bearer $bearer")
    )

    private fun checkout(holdId: UUID, key: String = "checkout-1", email: String = "anna@example.test") =
        post("/api/v1/orders")
            .header("Authorization", "Bearer ${TestTokens.token("CUSTOMER", customer)}")
            .header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON)
            .content("""{"holdId":"$holdId","customerContact":{"email":"$email","name":"Anna"}}""")

    private fun history(owner: UUID = customer) = get("/api/v1/orders")
        .header("Authorization", "Bearer ${TestTokens.token("CUSTOMER", owner)}")

    @Test
    fun `checkout returns a stable response on retry while history shows the latest state`() {
        val hold = holds.createHold(catalogSessionId, customer, listOf(catalogSeatId, insertSeat("A2")))
        val first = mvc.perform(checkout(hold))
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.status").value("PENDING_PAYMENT"))
            .andExpect(jsonPath("$.total.amount").value("100.00"))
            .andExpect(jsonPath("$.lines.length()").value(2))
            .andExpect(jsonPath("$.customerContact.name").value("Anna"))
            .andExpect(jsonPath("$.payment").hasJsonPath())
            .andReturn().response
        val id = json.readTree(first.contentAsString).get("orderId").asString()
        assertEquals("/api/v1/orders/$id", first.getHeader("Location"))
        jdbc.update("UPDATE orders SET status = 'PAID' WHERE id = ?", UUID.fromString(id))

        mvc.perform(checkout(hold))
            .andExpect(status().isCreated)
            .andExpect(header().string("Location", "/api/v1/orders/$id"))
            .andExpect(content().string(first.contentAsString))
        mvc.perform(checkout(hold, email = "other@example.test"))
            .andExpect(status().isUnprocessableContent)
            .andExpect(jsonPath("$.code").value("idempotency-key-reuse"))
        mvc.perform(checkout(hold, key = "another-key"))
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("hold-already-converted"))
        mvc.perform(history())
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].orderId").value(id))
            .andExpect(jsonPath("$.items[0].status").value("PAID"))
            .andExpect(jsonPath("$.items[0].lines.length()").value(2))
    }

    @Test
    fun `a concurrent checkout gets a conflict and can retry when the key is released`() {
        val hold = holds.createHold(catalogSessionId, customer, listOf(catalogSeatId))
        transaction.executeWithoutResult {
            assertTrue(keys.tryLock(customer, "checkout-1"))
            CompletableFuture.runAsync {
                mvc.perform(checkout(hold))
                    .andExpect(status().isConflict)
                    .andExpect(jsonPath("$.code").value("order-creation-in-progress"))
            }.get(10, TimeUnit.SECONDS)
        }
        mvc.perform(checkout(hold)).andExpect(status().isCreated)
    }

    @Test
    fun `only the owner can check out and a released hold cannot be used`() {
        val other = UUID.randomUUID()
        val hold = holds.createHold(catalogSessionId, other, listOf(catalogSeatId))
        mvc.perform(checkout(hold)).andExpect(status().isNotFound)
            .andExpect(jsonPath("$.code").value("not-found"))
        val mine = holds.createHold(catalogSessionId, customer, listOf(insertSeat("A2")))
        holds.releaseHold(mine, customer)
        mvc.perform(checkout(mine)).andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("hold-released"))
    }

    @Test
    fun `checkout rejects expired holds before the scheduler runs`() {
        val hold = holds.createHold(catalogSessionId, customer, listOf(catalogSeatId))
        jdbc.update(
            "UPDATE holds SET created_at = now() - interval '11 minutes', expires_at = now() - interval '1 minute' WHERE id = ?",
            hold
        )
        mvc.perform(checkout(hold)).andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("hold-expired"))
    }

    @Test
    fun `checkout rejects malformed requests and reports invalid fields`() {
        val hold = holds.createHold(catalogSessionId, customer, listOf(catalogSeatId))
        mvc.perform(post("/api/v1/orders")
            .header("Authorization", "Bearer ${TestTokens.token("CUSTOMER", customer)}")
            .contentType(MediaType.APPLICATION_JSON)
            .content("""{"holdId":"$hold","customerContact":{"email":"anna@example.test"}}"""))
            .andExpect(status().isBadRequest)
        mvc.perform(checkout(hold).contentType(MediaType.TEXT_PLAIN))
            .andExpect(status().isUnsupportedMediaType)
        mvc.perform(checkout(hold).header("Idempotency-Key", "another-key"))
            .andExpect(status().isBadRequest)
        for (invalid in listOf(
            """{"holdId":"$hold","customerContact":{"email":"a@b"},"customerId":"$customer"}""",
            """{"holdId":"$hold","customerContact":{"email":"a@b","role":"CUSTOMER"}}""",
            """{"holdId":"$hold","customerContact":{"email":123}}""",
            """{"holdId":"$hold","customerContact":{"email":"a@b","name":null}}""",
            """{"holdId":"$hold"}""", "{"
        )) {
            mvc.perform(checkout(hold).content(invalid)).andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("malformed-request"))
        }
        mvc.perform(checkout(hold, key = "short").content(
            """{"holdId":"$hold","customerContact":{"email":"invalid","name":" "}}"""
        )).andExpect(status().isUnprocessableContent)
            .andExpect(jsonPath("$.code").value("validation"))
            .andExpect(jsonPath("$.errors[*].field", containsInAnyOrder(
                "Idempotency-Key", "customerContact.email", "customerContact.name"
            )))
        mvc.perform(checkout(hold).content("""{"holdId":"invalid","customerContact":{"email":"a@b"}}"""))
            .andExpect(status().isUnprocessableContent)
            .andExpect(jsonPath("$.errors[0].field").value("holdId"))
        mvc.perform(checkout(hold).content("""{"holdId":"$hold","customerContact":{"email":"a@b"}}"""))
            .andExpect(status().isCreated)
    }

    @Test
    fun `history pages are stable across timestamp ties and newer purchases and isolated by owner`() {
        val tied = listOf(createOrder(), createOrder(listOf(insertSeat("A2"))))
            .sortedByDescending { it.toString() }
        jdbc.update("UPDATE orders SET created_at = now() - interval '1 day' WHERE sales_session_id = ?", sessionId)
        val newest = createOrder(listOf(insertSeat("A3")))
        val other = UUID.randomUUID()
        val otherHold = holds.createHold(catalogSessionId, other, listOf(insertSeat("A4")))
        creation.createOrder(other, "checkout-1", OrderCreationRequest(otherHold, CustomerContact("other@example.test")))

        val first = mvc.perform(history().param("limit", "2"))
            .andExpect(status().isOk)
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.limit").value(2))
            .andExpect(jsonPath("$.items.length()").value(2))
            .andExpect(jsonPath("$.items[0].orderId").value(newest.toString()))
            .andExpect(jsonPath("$.items[1].orderId").value(tied.first().toString()))
            .andReturn().response
        val cursor = json.readTree(first.contentAsString).get("nextCursor").asString()
        createOrder(listOf(insertSeat("A5")))
        mvc.perform(history().param("limit", "2").param("cursor", cursor))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].orderId").value(tied.last().toString()))
            .andExpect(jsonPath("$.nextCursor").hasJsonPath())
            .andExpect(jsonPath("$.nextCursor").doesNotExist())
        mvc.perform(history(other).param("cursor", cursor))
            .andExpect(status().isUnprocessableContent)
            .andExpect(jsonPath("$.errors[0].field").value("cursor"))
    }

    @Test
    fun `empty history includes defaults and a null next cursor`() {
        mvc.perform(history()).andExpect(status().isOk)
            .andExpect(content().json("""{"items":[],"nextCursor":null,"limit":20}"""))
    }

    @ParameterizedTest
    @ValueSource(strings = ["0", "-1", "101"])
    fun `out of range page sizes are rejected`(limit: String) {
        mvc.perform(history().param("limit", limit))
            .andExpect(status().isUnprocessableContent)
            .andExpect(jsonPath("$.errors[0].field").value("limit"))
    }

    @Test
    fun `malformed or repeated query parameters are rejected`() {
        val invalidQueries = listOf(
            history().param("cursor", "xyz"),
            history().param("limit", "2", "3"),
            history().param("limit", "invalid")
        )
        for (query in invalidQueries) {
            mvc.perform(query).andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("malformed-request"))
        }
    }

    @Test
    fun `missing or invalid credentials return a bearer challenge`() {
        mvc.perform(get("/api/v1/orders/${UUID.randomUUID()}"))
            .andExpect(status().isUnauthorized)
            .andExpect(header().string("WWW-Authenticate", "Bearer"))
            .andExpect(jsonPath("$.code").value("unauthenticated"))

        val invalidTokens = listOf(
            "invalid",
            TestTokens.token("CUSTOMER", audience = "other"),
            TestTokens.token("CUSTOMER", issuer = "https://other.test"),
            TestTokens.token("CUSTOMER", subject = null),
            TestTokens.token("CUSTOMER", subject = "invalid")
        )
        for (invalid in invalidTokens) {
            read(UUID.randomUUID(), invalid).andExpect(status().isUnauthorized)
                .andExpect(jsonPath("$.code").value("unauthenticated"))
        }
    }

    @Test
    fun `roles and ownership are enforced before disclosing order details`() {
        val order = createOrder()
        for (role in listOf("ORGANIZER", "GATE_STAFF")) {
            read(order, TestTokens.token(role, customer)).andExpect(status().isForbidden)
                .andExpect(jsonPath("$.code").value("forbidden"))
        }
        val unavailable = listOf(
            read(order, TestTokens.token("CUSTOMER")),
            read(UUID.randomUUID()),
            read("success"),
            read("1-1-1-1-1")
        )
        for (result in unavailable) {
            result.andExpect(status().isNotFound)
                .andExpect(jsonPath("$.code").value("not-found"))
                .andExpect(jsonPath("$.customerContact").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.orderId").doesNotHaveJsonPath())
        }
    }

    @Test
    fun `owner reads historical prices and labels for all seats`() {
        val order = createOrder(listOf(catalogSeatId, insertSeat("A2")))
        jdbc.update(
            "UPDATE session_seats SET catalog_price = '70.00', catalog_seat_label = 'B1' WHERE catalog_seat_id = ?",
            catalogSeatId
        )
        read(order).andExpect(status().isOk)
            .andExpect(header().string(CorrelationId.HEADER, "order-lookup"))
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.orderId").value(order.toString()))
            .andExpect(jsonPath("$.sessionId").value(catalogSessionId.toString()))
            .andExpect(jsonPath("$.eventId").isNotEmpty)
            .andExpect(jsonPath("$.customerContact.email").value("anna@example.test"))
            .andExpect(jsonPath("$.customerContact.name").value("Anna"))
            .andExpect(jsonPath("$.total.amount").value("100.00"))
            .andExpect(jsonPath("$.total.currency").value("EUR"))
            .andExpect(jsonPath("$.lines.length()").value(2))
            .andExpect(jsonPath("$.lines[*].label", containsInAnyOrder("A1", "A2")))
            .andExpect(jsonPath("$.lines[*].price.amount", everyItem(equalTo("50.00"))))
            .andExpect(jsonPath("$.createdAt").isNotEmpty)
            .andExpect(jsonPath("$.paymentStartDeadline").isNotEmpty)
            .andExpect(jsonPath("$.payment").hasJsonPath())
            .andExpect(jsonPath("$.principal").doesNotHaveJsonPath())
    }

    @Test
    fun `legacy orders can be read without contact data and expose the public status`() {
        val order = createOrder()
        val statuses = mapOf("PAYMENT_FAILED" to "FAILED", "CANCELLED" to "CANCELLED", "EXPIRED" to "EXPIRED")
        for ((stored, expected) in statuses) {
            jdbc.update("UPDATE orders SET status = ?, customer_email = NULL WHERE id = ?", stored, order)
            read(order).andExpect(status().isOk)
                .andExpect(jsonPath("$.status").value(expected))
                .andExpect(jsonPath("$.customerContact").hasJsonPath())
                .andExpect(jsonPath("$.customerContact").doesNotExist())
        }
    }

    @Test
    fun `only the payment event changes the order from pending to paid`() {
        val order = createOrder()
        repeat(2) {
            read(order).andExpect(status().isOk)
                .andExpect(jsonPath("$.status").value("PENDING_PAYMENT"))
        }
        jdbc.update("UPDATE orders SET payment_requested_at = now() WHERE id = ?", order)
        payments.handlePaymentSuccess(paymentSucceededEvent(eventId, order, paymentId))
        repeat(2) {
            read(order).andExpect(status().isOk)
                .andExpect(jsonPath("$.status").value("PAID"))
        }
        assertEquals(1L, jdbc.queryForObject(
            "SELECT count(*) FROM outgoing_messages WHERE payload->'data'->>'orderId' = ?",
            Long::class.java, order.toString()
        ))
    }
}
