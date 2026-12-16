package it.polito.wa2.group8.sales.controller

import it.polito.wa2.group8.sales.IntegrationTestBase
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import it.polito.wa2.group8.sales.services.HoldServiceI
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.context.WebApplicationContext
import it.polito.wa2.group8.sales.HoldIntegrationTestBase
import it.polito.wa2.group8.sales.domain.HoldStatus
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import java.security.Principal
import java.util.UUID
import kotlin.collections.component1
import kotlin.collections.component2


class HoldControllerIntegrationTest : HoldIntegrationTestBase() {

    @Autowired
    lateinit var context: WebApplicationContext

    @Autowired
    lateinit var holdService: HoldServiceI

    private lateinit var mockMvc: MockMvc

    @BeforeEach
    fun setUp() {
        mockMvc = MockMvcBuilders
            .webAppContextSetup(context)
            .build()
    }

    private fun seatStatus(
        seatId: UUID = catalogSeatId
    ): String =
        jdbc.queryForObject(
            """
        SELECT status
        FROM session_seats
        WHERE sales_session_id = ?
          AND catalog_seat_id = ?
        """.trimIndent(),
            String::class.java,
            sessionId,
            seatId
        )!!

    private fun verifyNoHoldCreated() {

        val count = jdbc.queryForObject(
            """
        SELECT COUNT(*)
        FROM holds
        WHERE sales_session_id = ?
        """.trimIndent(),
            Long::class.java,
            sessionId
        )

        assertEquals(0L, count)
        assertEquals("FREE", seatStatus())
    }

    private fun prepareHoldRequest(
        method: String,
        customerId: UUID
    ): Pair<UUID?, MockHttpServletRequestBuilder> {

        if (method == "POST") {

            val request = post(
                "/api/v1/sessions/{sessionId}/holds",
                catalogSessionId
            )
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                {
                    "seatIds": ["$catalogSeatId"]
                }
                """.trimIndent()
                )

            return null to request
        }

        require(method == "GET" || method == "DELETE")

        val holdId = holdService.createHold(
            catalogSessionId,
            customerId,
            listOf(catalogSeatId)
        )

        val endpoint = "/api/v1/holds/{holdId}"

        val request = when (method) {
            "GET" -> get(endpoint, holdId)
            else -> delete(endpoint, holdId)
        }

        return holdId to request
    }

    private fun verifyHoldConflict(
        expectedCode: String,
        seatIds: List<UUID> = listOf(catalogSeatId)
    ) {

        val customerId = UUID.randomUUID()

        val (_, request) = prepareHoldRequest(
            "POST",
            customerId
        )

        val seatsJson = seatIds.joinToString(
            prefix = "[",
            postfix = "]"
        ) { "\"$it\"" }

        mockMvc.perform(
            request
                .principal(
                    Principal { customerId.toString() }
                )
                .with { req ->
                    req.addUserRole("CUSTOMER")
                    req
                }
                .content(
                    """
                {
                    "seatIds": $seatsJson
                }
                """.trimIndent()
                )
        )
            .andExpect(status().isConflict)
            .andExpect(
                content().contentTypeCompatibleWith(
                    MediaType.APPLICATION_PROBLEM_JSON
                )
            )
            .andExpect(jsonPath("$.status").value(409))
            .andExpect(jsonPath("$.code").value(expectedCode))
            .andExpect(
                jsonPath("$.type")
                    .value("https://tickets.example.com/problems/$expectedCode")
            )
            .andExpect(
                header().doesNotExist(HttpHeaders.LOCATION)
            )

        val count = jdbc.queryForObject(
            """
        SELECT COUNT(*)
        FROM holds
        WHERE sales_session_id = ?
          AND customer_id = ?
        """.trimIndent(),
            Long::class.java,
            sessionId,
            customerId
        )

        assertEquals(0L, count)
    }

    @Test
    fun `customer creates a hold successfully`() {

        val customerId = UUID.randomUUID()

        val result = mockMvc.perform(
            post(
                "/api/v1/sessions/{sessionId}/holds",
                catalogSessionId
            )
                .principal(
                    Principal { customerId.toString() }
                )
                .with { request ->
                    request.addUserRole("CUSTOMER")
                    request
                }
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                {
                    "seatIds": ["$catalogSeatId"]
                }
                """.trimIndent()
                )
        )
            .andExpect(status().isCreated)
            .andExpect(
                content().contentTypeCompatibleWith(
                    MediaType.APPLICATION_JSON
                )
            )
            .andExpect(jsonPath("$.holdId").isNotEmpty())
            .andExpect(
                jsonPath("$.sessionId")
                    .value(catalogSessionId.toString())
            )
            .andExpect(jsonPath("$.status").value("ACTIVE"))
            .andExpect(jsonPath("$.seats.length()").value(1))
            .andExpect(
                jsonPath("$.seats[0].seatId")
                    .value(catalogSeatId.toString())
            )
            .andExpect(jsonPath("$.seats[0].label").value("A1"))
            .andExpect(jsonPath("$.total.amount").value("50.00"))
            .andExpect(jsonPath("$.total.currency").value("EUR"))
            .andExpect(jsonPath("$.expiresAt").isNotEmpty())
            .andExpect(jsonPath("$.customerId").doesNotHaveJsonPath())

        val holdId = jdbc.queryForObject(
            """
        SELECT h.id
        FROM holds h
        JOIN hold_items i ON i.hold_id = h.id
        JOIN session_seats s ON s.id = i.sales_seat_id
        WHERE h.customer_id = ?
          AND h.sales_session_id = ?
          AND h.status = 'ACTIVE'
          AND s.catalog_seat_id = ?
          AND s.status = 'HELD'
        """.trimIndent(),
            UUID::class.java,
            customerId,
            sessionId,
            catalogSeatId
        )!!

        result
            .andExpect(
                jsonPath("$.holdId").value(holdId.toString())
            )
            .andExpect(
                header().string(
                    HttpHeaders.LOCATION,
                    "/api/v1/holds/$holdId"
                )
            )
    }

    @Test
    fun `customer retrieves own hold with original prices`() {

        val customerId = UUID.randomUUID()

        val holdId = holdService.createHold(
            catalogSessionId,
            customerId,
            listOf(catalogSeatId)
        )

        val updated = jdbc.update(
            """
        UPDATE session_seats
        SET catalog_price = '70.00'
        WHERE sales_session_id = ?
          AND catalog_seat_id = ?
        """.trimIndent(),
            sessionId,
            catalogSeatId
        )

        assertEquals(1, updated)

        mockMvc.perform(
            get(
                "/api/v1/holds/{holdId}",
                holdId
            )
                .principal(
                    Principal { customerId.toString() }
                )
                .with { request ->
                    request.addUserRole("CUSTOMER")
                    request
                }
        )
            .andExpect(status().isOk)
            .andExpect(
                content().contentTypeCompatibleWith(
                    MediaType.APPLICATION_JSON
                )
            )
            .andExpect(
                jsonPath("$.holdId")
                    .value(holdId.toString())
            )
            .andExpect(
                jsonPath("$.sessionId")
                    .value(catalogSessionId.toString())
            )
            .andExpect(jsonPath("$.status").value("ACTIVE"))
            .andExpect(jsonPath("$.seats.length()").value(1))
            .andExpect(
                jsonPath("$.seats[0].seatId")
                    .value(catalogSeatId.toString())
            )
            .andExpect(jsonPath("$.seats[0].label").value("A1"))
            .andExpect(jsonPath("$.seats[0].sector").value("Platea"))
            .andExpect(
                jsonPath("$.seats[0].price.amount")
                    .value("50.00")
            )
            .andExpect(
                jsonPath("$.seats[0].price.currency")
                    .value("EUR")
            )
            .andExpect(jsonPath("$.total.amount").value("50.00"))
            .andExpect(jsonPath("$.total.currency").value("EUR"))
            .andExpect(jsonPath("$.expiresAt").isNotEmpty())
            .andExpect(jsonPath("$.customerId").doesNotHaveJsonPath())
    }

    @Test
    fun `repeated delete preserves another customers hold`() {

        val anna = UUID.randomUUID()
        val luca = UUID.randomUUID()

        val firstHold = holdService.createHold(
            catalogSessionId,
            anna,
            listOf(catalogSeatId)
        )

        assertEquals("HELD", seatStatus())

        fun releaseFirstHold() {

            mockMvc.perform(
                delete(
                    "/api/v1/holds/{holdId}",
                    firstHold
                )
                    .principal(
                        Principal { anna.toString() }
                    )
                    .with { request ->
                        request.addUserRole("CUSTOMER")
                        request
                    }
            )
                .andExpect(status().isNoContent)
                .andExpect(content().string(""))
        }

        releaseFirstHold()

        assertEquals(
            HoldStatus.RELEASED,
            holdService.getHold(firstHold, anna).status
        )

        assertEquals("FREE", seatStatus())

        val secondHold = holdService.createHold(
            catalogSessionId,
            luca,
            listOf(catalogSeatId)
        )

        assertEquals("HELD", seatStatus())

        releaseFirstHold()

        assertEquals(
            HoldStatus.RELEASED,
            holdService.getHold(firstHold, anna).status
        )

        assertEquals(
            HoldStatus.ACTIVE,
            holdService.getHold(secondHold, luca).status
        )

        assertEquals("HELD", seatStatus())
    }

    @ParameterizedTest
    @ValueSource(strings = ["GET", "DELETE"])
    fun `customer cannot access another customers hold`(
        method: String
    ) {

        val anna = UUID.randomUUID()
        val luca = UUID.randomUUID()

        val holdId = holdService.createHold(
            catalogSessionId,
            anna,
            listOf(catalogSeatId)
        )

        val endpoint = "/api/v1/holds/{holdId}"

        val request = when (method) {
            "GET" -> get(endpoint, holdId)
            "DELETE" -> delete(endpoint, holdId)
            else -> error("Unexpected method: $method")
        }

        mockMvc.perform(
            request
                .principal(
                    Principal { luca.toString() }
                )
                .with { req ->
                    req.addUserRole("CUSTOMER")
                    req
                }
        )
            .andExpect(status().isNotFound)
            .andExpect(
                content().contentTypeCompatibleWith(
                    MediaType.APPLICATION_PROBLEM_JSON
                )
            )
            .andExpect(jsonPath("$.status").value(404))
            .andExpect(jsonPath("$.code").value("not-found"))
            .andExpect(jsonPath("$.holdId").doesNotHaveJsonPath())
            .andExpect(jsonPath("$.customerId").doesNotHaveJsonPath())
            .andExpect(jsonPath("$.seats").doesNotHaveJsonPath())

        val originalHold = holdService.getHold(
            holdId,
            anna
        )

        assertEquals(HoldStatus.ACTIVE, originalHold.status)
        assertEquals("HELD", seatStatus())
    }

    @ParameterizedTest
    @CsvSource(
        "POST, ORGANIZER",
        "GET, ORGANIZER",
        "DELETE, ORGANIZER",
        "POST, GATE_STAFF",
        "GET, GATE_STAFF",
        "DELETE, GATE_STAFF",
        "POST,",
        "GET,",
        "DELETE,"
    )
    fun `hold endpoints require customer role`(
        method: String,
        role: String?
    ) {

        val customerId = UUID.randomUUID()

        val (holdId, request) = prepareHoldRequest(
            method,
            customerId
        )

        mockMvc.perform(
            request
                .principal(
                    Principal { customerId.toString() }
                )
                .with { req ->

                    if (role != null) {
                        req.addUserRole(role)
                    }

                    req
                }
        )
            .andExpect(status().isForbidden)
            .andExpect(
                content().contentTypeCompatibleWith(
                    MediaType.APPLICATION_PROBLEM_JSON
                )
            )
            .andExpect(jsonPath("$.status").value(403))
            .andExpect(jsonPath("$.code").value("forbidden"))

        if (holdId == null) {

            assertEquals("FREE", seatStatus())

        } else {

            val hold = holdService.getHold(
                holdId,
                customerId
            )

            assertEquals(HoldStatus.ACTIVE, hold.status)
            assertEquals("HELD", seatStatus())
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["POST", "GET", "DELETE"])
    fun `anonymous users cannot access hold endpoints`(
        method: String
    ) {

        val customerId = UUID.randomUUID()

        val (holdId, request) = prepareHoldRequest(
            method,
            customerId
        )

        mockMvc.perform(request)
            .andExpect(status().isUnauthorized)
            .andExpect(
                header().string(
                    HttpHeaders.WWW_AUTHENTICATE,
                    "Bearer"
                )
            )
            .andExpect(
                content().contentTypeCompatibleWith(
                    MediaType.APPLICATION_PROBLEM_JSON
                )
            )
            .andExpect(jsonPath("$.status").value(401))
            .andExpect(jsonPath("$.code").value("unauthenticated"))
            .andExpect(jsonPath("$.title").value("unauthenticated"))
            .andExpect(
                jsonPath("$.type")
                    .value("https://tickets.example.com/problems/unauthenticated")
            )

        if (holdId == null) {

            val count = jdbc.queryForObject(
                """
            SELECT COUNT(*)
            FROM holds
            WHERE sales_session_id = ?
            """.trimIndent(),
                Long::class.java,
                sessionId
            )

            assertEquals(0L, count)
            assertEquals("FREE", seatStatus())

        } else {

            val hold = holdService.getHold(
                holdId,
                customerId
            )

            assertEquals(HoldStatus.ACTIVE, hold.status)
            assertEquals("HELD", seatStatus())
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["customerId", "price"])
    fun `hold creation rejects additional JSON fields`(
        field: String
    ) {

        val customerId = UUID.randomUUID()

        val value = when (field) {
            "customerId" -> UUID.randomUUID().toString()
            "price" -> "0.01"
            else -> error("Unexpected field: $field")
        }

        val (_, request) = prepareHoldRequest(
            "POST",
            customerId
        )

        mockMvc.perform(
            request
                .principal(
                    Principal { customerId.toString() }
                )
                .with { req ->
                    req.addUserRole("CUSTOMER")
                    req
                }
                .content(
                    """
                {
                    "seatIds": ["$catalogSeatId"],
                    "$field": "$value"
                }
                """.trimIndent()
                )
        )
            .andExpect(status().isBadRequest)
            .andExpect(
                content().contentTypeCompatibleWith(
                    MediaType.APPLICATION_PROBLEM_JSON
                )
            )
            .andExpect(jsonPath("$.status").value(400))
            .andExpect(
                jsonPath("$.code").value("malformed-request")
            )
            .andExpect(
                header().doesNotExist(HttpHeaders.LOCATION)
            )

        verifyNoHoldCreated()
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "",
            "{",
            """{"seatIds":[}""",
            "[]",
            "{}",
            """{"seatIds":"A1"}""",
            """{"seatIds":null}""",
            """{"seatIds":[null]}""",
            """{"seatIds":[1]}"""
        ]
    )
    fun `hold creation rejects malformed JSON`(
        body: String
    ) {

        val customerId = UUID.randomUUID()

        val (_, request) = prepareHoldRequest(
            "POST",
            customerId
        )

        mockMvc.perform(
            request
                .principal(
                    Principal { customerId.toString() }
                )
                .with { req ->
                    req.addUserRole("CUSTOMER")
                    req
                }
                .content(body)
        )
            .andExpect(status().isBadRequest)
            .andExpect(
                content().contentTypeCompatibleWith(
                    MediaType.APPLICATION_PROBLEM_JSON
                )
            )
            .andExpect(jsonPath("$.status").value(400))
            .andExpect(
                jsonPath("$.code").value("malformed-request")
            )
            .andExpect(
                jsonPath("$.title").value("malformed request")
            )
            .andExpect(
                header().doesNotExist(HttpHeaders.LOCATION)
            )

        verifyNoHoldCreated()
    }

    @ParameterizedTest
    @CsvSource(
        "empty, validation",
        "invalid, validation",
        "duplicate, validation",
        "unknown, validation",
        "limit, max-seats-exceeded"
    )
    fun `hold creation rejects invalid seat selections`(
        scenario: String,
        expectedCode: String
    ) {

        val customerId = UUID.randomUUID()

        val seatIds = when (scenario) {

            "empty" -> emptyList()

            "invalid" -> listOf("invalid-id")

            "duplicate" -> listOf(
                catalogSeatId.toString(),
                catalogSeatId.toString()
            )

            "unknown" -> listOf(
                catalogSeatId.toString(),
                UUID.randomUUID().toString()
            )

            "limit" -> listOf(
                catalogSeatId,
                insertSeat("A2"),
                insertSeat("A3"),
                insertSeat("A4"),
                insertSeat("A5")
            ).map { it.toString() }

            else -> error("Unexpected scenario: $scenario")
        }

        val seatsJson = seatIds.joinToString(
            prefix = "[",
            postfix = "]"
        ) { "\"$it\"" }

        val (_, request) = prepareHoldRequest(
            "POST",
            customerId
        )

        mockMvc.perform(
            request
                .principal(
                    Principal { customerId.toString() }
                )
                .with { req ->
                    req.addUserRole("CUSTOMER")
                    req
                }
                .content(
                    """
                {
                    "seatIds": $seatsJson
                }
                """.trimIndent()
                )
        )
            .andExpect(status().isUnprocessableContent)
            .andExpect(
                content().contentTypeCompatibleWith(
                    MediaType.APPLICATION_PROBLEM_JSON
                )
            )
            .andExpect(jsonPath("$.status").value(422))
            .andExpect(jsonPath("$.code").value(expectedCode))
            .andExpect(
                jsonPath("$.errors[0].field").value("seatIds")
            )
            .andExpect(
                jsonPath("$.errors[0].message").isNotEmpty()
            )
            .andExpect(
                header().doesNotExist(HttpHeaders.LOCATION)
            )

        verifyNoHoldCreated()

        val unavailableSeats = jdbc.queryForObject(
            """
        SELECT COUNT(*)
        FROM session_seats
        WHERE sales_session_id = ?
          AND status <> 'FREE'
        """.trimIndent(),
            Long::class.java,
            sessionId
        )

        assertEquals(0L, unavailableSeats)
    }

    @ParameterizedTest
    @ValueSource(strings = ["HELD", "SOLD"])
    fun `hold creation rejects unavailable seats`(
        initialStatus: String
    ) {

        val anna = UUID.randomUUID()
        val secondSeat = insertSeat("A2")

        val originalHold = if (initialStatus == "HELD") {

            holdService.createHold(
                catalogSessionId,
                anna,
                listOf(secondSeat)
            )

        } else {

            val updated = jdbc.update(
                """
            UPDATE session_seats
            SET status = 'SOLD'
            WHERE sales_session_id = ?
              AND catalog_seat_id = ?
            """.trimIndent(),
                sessionId,
                secondSeat
            )

            assertEquals(1, updated)

            null
        }

        assertEquals("FREE", seatStatus())
        assertEquals(initialStatus, seatStatus(secondSeat))

        verifyHoldConflict(
            expectedCode = "seats-unavailable",
            seatIds = listOf(catalogSeatId, secondSeat)
        )

        assertEquals("FREE", seatStatus())
        assertEquals(initialStatus, seatStatus(secondSeat))

        if (originalHold != null) {

            val hold = holdService.getHold(
                originalHold,
                anna
            )

            assertEquals(HoldStatus.ACTIVE, hold.status)
        }
    }

    @ParameterizedTest
    @CsvSource(
        "1, 2",
        "-2, -1"
    )
    fun `hold creation rejects closed sales`(
        startHours: Int,
        endHours: Int
    ) {

        val updated = jdbc.update(
            """
        UPDATE sales_sessions
        SET catalog_sales_start_at =
                NOW() + ? * INTERVAL '1 hour',
            catalog_sales_end_at =
                NOW() + ? * INTERVAL '1 hour'
        WHERE id = ?
        """.trimIndent(),
            startHours,
            endHours,
            sessionId
        )

        assertEquals(1, updated)

        verifyHoldConflict(
            expectedCode = "sales-not-open"
        )

        verifyNoHoldCreated()
    }
}