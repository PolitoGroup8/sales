package it.polito.wa2.group8.sales.security

import it.polito.wa2.group8.sales.HoldIntegrationTestBase
import it.polito.wa2.group8.sales.correlation.CorrelationId
import it.polito.wa2.group8.sales.domain.HoldStatus
import it.polito.wa2.group8.sales.domain.CustomerContact
import it.polito.wa2.group8.sales.domain.OrderCreationRequest
import it.polito.wa2.group8.sales.services.HoldServiceI
import it.polito.wa2.group8.sales.services.OrderCreationServiceI
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.web.server.LocalServerPort
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant
import java.util.UUID

/**
 * The Sales table of the role by endpoint matrix (M4), with real HTTP requests and signed tokens:
 * everything is as in production except the key, which is of the test.
 */
class SecurityIntegrationTest : HoldIntegrationTestBase() {

    @LocalServerPort
    private var port = 0

    @Autowired
    lateinit var holdService: HoldServiceI

    @Autowired
    lateinit var orders: OrderCreationServiceI

    private val customerId = UUID.randomUUID()

    /** Placeholders: {session} is on sale, {hold} and {order} belong to [customerId]. */
    private fun call(method: String, path: String, token: String?): HttpResponse<String> {
        var target = path.replace("{session}", catalogSessionId.toString())
        if ("{hold}" in target) target = target.replace("{hold}", createHold().toString())

        if ("{order}" in target) {
            val order = orders.createOrder(
                customerId, UUID.randomUUID().toString(),
                OrderCreationRequest(createHold(), CustomerContact("customer@example.test"))
            )
            target = target.replace("{order}", order.orderId.toString())
        }

        val body = when {
            method != "POST" -> HttpRequest.BodyPublishers.noBody()
            target == "/api/v1/orders" -> HttpRequest.BodyPublishers.ofString(
                """{"holdId":"${createHold()}","customerContact":{"email":"customer@example.test"}}"""
            )
            else -> HttpRequest.BodyPublishers.ofString("""{"seatIds":["$catalogSeatId"]}""")
        }
        val request = HttpRequest.newBuilder(URI("http://localhost:$port$target"))
            .method(method, body)
            .header("Content-Type", "application/json")
        if (method == "POST" && target == "/api/v1/orders") {
            request.header("Idempotency-Key", UUID.randomUUID().toString())
        }
        if (token != null) request.header("Authorization", "Bearer $token")
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun createHold() = holdService.createHold(catalogSessionId, customerId, listOf(catalogSeatId))

    private fun assertProblem(status: Int, code: String, response: HttpResponse<String>) {
        assertEquals(status, response.statusCode(), response.body())
        assertEquals("application/problem+json", response.headers().firstValue("Content-Type").orElse(null))
        assertTrue("\"code\":\"$code\"" in response.body(), response.body())
    }

    // ── The matrix ───────────────────────────────────────────────────────────

    @ParameterizedTest(name = "{0} {1} as {2}: {3}")
    @CsvSource(
        "GET,    /api/v1/sessions/{session}/seats/availability, ,           401",
        "GET,    /api/v1/sessions/{session}/seats/availability, CUSTOMER,   200",
        "GET,    /api/v1/sessions/{session}/seats/availability, ORGANIZER,  200",
        "GET,    /api/v1/sessions/{session}/seats/availability, GATE_STAFF, 200",
        "GET,    /api/v1/sessions/{session}/seats/availability, OTHER,      403",

        "POST,   /api/v1/sessions/{session}/holds,              ,           401",
        "POST,   /api/v1/sessions/{session}/holds,              CUSTOMER,   201",
        "POST,   /api/v1/sessions/{session}/holds,              ORGANIZER,  403",
        "POST,   /api/v1/sessions/{session}/holds,              GATE_STAFF, 403",

        "GET,    /api/v1/holds/{hold},                          ,           401",
        "GET,    /api/v1/holds/{hold},                          CUSTOMER,   200",
        "GET,    /api/v1/holds/{hold},                          ORGANIZER,  403",
        "GET,    /api/v1/holds/{hold},                          GATE_STAFF, 403",

        "DELETE, /api/v1/holds/{hold},                          ,           401",
        "DELETE, /api/v1/holds/{hold},                          CUSTOMER,   204",
        "DELETE, /api/v1/holds/{hold},                          ORGANIZER,  403",
        "DELETE, /api/v1/holds/{hold},                          GATE_STAFF, 403",

        "POST,   /api/v1/orders,                                ,           401",
        "POST,   /api/v1/orders,                                CUSTOMER,   201",
        "POST,   /api/v1/orders,                                ORGANIZER,  403",
        "POST,   /api/v1/orders,                                GATE_STAFF, 403",

        "GET,    /api/v1/orders,                                ,           401",
        "GET,    /api/v1/orders,                                CUSTOMER,   200",
        "GET,    /api/v1/orders,                                ORGANIZER,  403",
        "GET,    /api/v1/orders,                                GATE_STAFF, 403",

        "GET,    /api/v1/orders/{order},                        ,           401",
        "GET,    /api/v1/orders/{order},                        CUSTOMER,   200",
        "GET,    /api/v1/orders/{order},                        ORGANIZER,  403",
        "GET,    /api/v1/orders/{order},                        GATE_STAFF, 403",

        "POST,   /api/v1/orders/{order}/payments,               ,           401",
        "POST,   /api/v1/orders/{order}/payments,               CUSTOMER,   202",
        "POST,   /api/v1/orders/{order}/payments,               ORGANIZER,  403",
        "POST,   /api/v1/orders/{order}/payments,               GATE_STAFF, 403",
    )
    fun `each role gets the answer of the matrix`(method: String, path: String, role: String?, expected: Int) {
        val response = call(method, path, role?.let { TestTokens.token(it, customerId) })

        when (expected) {
            401 -> {
                assertProblem(401, "unauthenticated", response)
                assertEquals("Bearer", response.headers().firstValue("WWW-Authenticate").orElse(null))
            }
            403 -> assertProblem(403, "forbidden", response)
            else -> assertEquals(expected, response.statusCode(), response.body())
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["GET", "DELETE"])
    fun `the hold of another customer is not found`(method: String) {
        val hold = createHold()

        assertProblem(404, "not-found", call(method, "/api/v1/holds/$hold", TestTokens.token("CUSTOMER")))

        assertEquals(HoldStatus.ACTIVE, holdService.getHold(hold, customerId).status)
    }

    @ParameterizedTest
    @ValueSource(strings = ["/api/v1/not-in-the-matrix", "/api/v1/holds", "/", "/error"])
    fun `an endpoint without a rule is closed to everybody`(path: String) {
        assertProblem(401, "unauthenticated", call("GET", path, null))
        for (role in listOf("CUSTOMER", "ORGANIZER", "GATE_STAFF")) {
            assertProblem(403, "forbidden", call("GET", path, TestTokens.token(role)))
        }
    }

    // ── The token ────────────────────────────────────────────────────────────

    @ParameterizedTest
    @ValueSource(
        strings = ["expired", "wrong issuer", "wrong audience", "forged signature", "unknown key", "alg none", "garbage"]
    )
    fun `a token that is not valid is refused`(problem: String) {
        val token = when (problem) {
            "expired" -> TestTokens.token("CUSTOMER", expiresAt = Instant.now().minusSeconds(120))
            "wrong issuer" -> TestTokens.token("CUSTOMER", issuer = "http://keycloak.test/realms/other")
            "wrong audience" -> TestTokens.token("CUSTOMER", audience = "other-api")
            "forged signature" -> TestTokens.token("CUSTOMER", signedWith = TestTokens.forgedKey)
            "unknown key" -> TestTokens.token("CUSTOMER", signedWith = TestTokens.unknownKey)
            "alg none" -> TestTokens.unsignedToken("CUSTOMER")
            else -> "garbage"
        }

        val response = call("GET", "/api/v1/sessions/{session}/seats/availability", token)

        assertProblem(401, "unauthenticated", response)
    }

    // ── The response ─────────────────────────────────────────────────────────

    @Test
    fun `refused requests have the security headers and the correlation id too`() {
        val headers = call("GET", "/api/v1/holds/{hold}", null).headers()

        assertEquals("nosniff", headers.firstValue("X-Content-Type-Options").orElse(null))
        assertTrue("default-src 'none'" in headers.firstValue("Content-Security-Policy").orElse(""))
        assertTrue(headers.firstValue(CorrelationId.HEADER).isPresent)
        assertTrue(headers.allValues("Set-Cookie").isEmpty(), "no session, no cookies")
    }
}
