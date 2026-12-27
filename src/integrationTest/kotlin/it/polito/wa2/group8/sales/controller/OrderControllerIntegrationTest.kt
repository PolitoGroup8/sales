package it.polito.wa2.group8.sales.controller

import it.polito.wa2.group8.sales.HoldIntegrationTestBase
import it.polito.wa2.group8.sales.correlation.CorrelationId
import it.polito.wa2.group8.sales.correlation.CorrelationIdFilter
import it.polito.wa2.group8.sales.domain.CustomerContact
import it.polito.wa2.group8.sales.domain.OrderCreationRequest
import it.polito.wa2.group8.sales.messaging.service.PaymentsEventHandlerI
import it.polito.wa2.group8.sales.security.TestTokens
import it.polito.wa2.group8.sales.services.HoldServiceI
import it.polito.wa2.group8.sales.services.OrderCreationServiceI
import it.polito.wa2.group8.sales.unit.TestFixtures.paymentSucceededEvent
import org.hamcrest.Matchers.containsInAnyOrder
import org.hamcrest.Matchers.equalTo
import org.hamcrest.Matchers.everyItem
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.security.web.FilterChainProxy
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.test.web.servlet.setup.DefaultMockMvcBuilder
import org.springframework.web.context.WebApplicationContext
import java.util.UUID

class OrderControllerIntegrationTest : HoldIntegrationTestBase() {

    @Autowired lateinit var context: WebApplicationContext
    @Autowired lateinit var security: FilterChainProxy
    @Autowired lateinit var correlation: CorrelationIdFilter
    @Autowired lateinit var holds: HoldServiceI
    @Autowired lateinit var creation: OrderCreationServiceI
    @Autowired lateinit var payments: PaymentsEventHandlerI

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
