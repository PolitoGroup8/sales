package it.polito.wa2.group8.sales.unit.controllers

import it.polito.wa2.group8.sales.controllers.SeatAvailabilityController
import it.polito.wa2.group8.sales.domain.*
import it.polito.wa2.group8.sales.exceptions.SessionNotFoundException
import it.polito.wa2.group8.sales.services.impl.SeatAvailabilityService
import it.polito.wa2.group8.sales.unit.TestFixtures.CATALOG_SESSION_ID
import it.polito.wa2.group8.sales.unit.TestFixtures.CATALOG_SEAT_ID
import it.polito.wa2.group8.sales.unit.TestFixtures.CUSTOMER_ID
import it.polito.wa2.group8.sales.unit.TestFixtures.SECTOR_ID
import it.polito.wa2.group8.sales.controllers.SalesExceptionHandler
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.NullSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.json.JsonCompareMode
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import java.security.Principal
import java.time.OffsetDateTime

class SeatAvailabilityControllerTest {

    private val service = mock<SeatAvailabilityService>()

    private val mockMvc = MockMvcBuilders
        .standaloneSetup(
            SeatAvailabilityController(service)
        )
        .setControllerAdvice(SalesExceptionHandler())
        .build()

    private val endpoint =
        "/api/v1/sessions/{sessionId}/seats/availability"

    private val principal = Principal {
        CUSTOMER_ID.toString()
    }

    private val availability = SessionAvailability(
        sessionId = CATALOG_SESSION_ID,
        maxSeatsPerOrder = 4,
        salesOpensAt = OffsetDateTime.parse(
            "2026-12-10T09:00:00Z"
        ),
        salesClosesAt = OffsetDateTime.parse(
            "2026-12-20T18:00:00Z"
        ),
        seats = listOf(
            SeatAvailability(
                seatId = CATALOG_SEAT_ID,
                label = "A1",
                sectorId = SECTOR_ID,
                sector = "Platea",
                status = SeatStatus.FREE,
                price = OrderPrice("50.00", "EUR")
            )
        )
    )

    private fun authenticatedRequest(
        role: String?,
        sessionId: String = CATALOG_SESSION_ID.toString()
    ): ResultActions {

        return mockMvc.perform(
            get(endpoint, sessionId)
                .principal(principal)
                .with { request ->

                    if (role != null) {
                        request.addUserRole(role)
                    }

                    request
                }
        )
    }

    private fun verifyProblem(
        result: ResultActions,
        expectedStatus: Int,
        code: String
    ) {

        result
            .andExpect(status().`is`(expectedStatus))
            .andExpect(
                content().contentTypeCompatibleWith(
                    MediaType.APPLICATION_PROBLEM_JSON
                )
            )
            .andExpect(
                jsonPath("$.type")
                    .value("https://tickets.example.com/problems/$code")
            )
            .andExpect(
                jsonPath("$.title")
                    .value(code.replace("-", " "))
            )
            .andExpect(
                jsonPath("$.status")
                    .value(expectedStatus)
            )
            .andExpect(
                jsonPath("$.code")
                    .value(code)
            )
    }

    @ParameterizedTest
    @ValueSource(
        strings = ["CUSTOMER", "ORGANIZER", "GATE_STAFF"]
    )
    fun `authorized roles can read seat availability`(
        role: String
    ) {

        whenever(
            service.getAvailability(CATALOG_SESSION_ID)
        ).thenReturn(availability)

        authenticatedRequest(role)
            .andExpect(status().isOk)
            .andExpect(
                content().contentTypeCompatibleWith(
                    MediaType.APPLICATION_JSON
                )
            )
            .andExpect(
                content().json(
                    """
                {
                  "sessionId": "$CATALOG_SESSION_ID",
                  "maxSeatsPerOrder": 4,
                  "salesOpensAt": "2026-12-10T09:00:00Z",
                  "salesClosesAt": "2026-12-20T18:00:00Z",
                  "seats": [
                    {
                      "seatId": "$CATALOG_SEAT_ID",
                      "label": "A1",
                      "sectorId": "$SECTOR_ID",
                      "sector": "Platea",
                      "status": "FREE",
                      "price": {
                        "amount": "50.00",
                        "currency": "EUR"
                      }
                    }
                  ]
                }
                """.trimIndent(),
                    JsonCompareMode.STRICT
                )
            )

        verify(service).getAvailability(CATALOG_SESSION_ID)
    }

    @Test
    fun `anonymous user receives 401`() {

        val result = mockMvc.perform(
            get(endpoint, CATALOG_SESSION_ID)
        )

        verifyProblem(
            result,
            401,
            "unauthenticated"
        )

        result.andExpect(
            header().string(
                HttpHeaders.WWW_AUTHENTICATE,
                "Bearer"
            )
        )

        verifyNoInteractions(service)
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = ["VIEWER"])
    fun `unauthorized roles receive 403`(
        role: String?
    ) {

        val result = authenticatedRequest(role)

        verifyProblem(
            result,
            403,
            "forbidden"
        )

        verifyNoInteractions(service)
    }

    @ParameterizedTest
    @ValueSource(
        strings = ["invalid-id", "1-1-1-1-1"]
    )
    fun `invalid session identifiers receive 404`(
        invalidId: String
    ) {

        val result = authenticatedRequest(
            role = "CUSTOMER",
            sessionId = invalidId
        )

        verifyProblem(
            result,
            404,
            "not-found"
        )

        verifyNoInteractions(service)
    }

    @Test
    fun `unknown session receives 404`() {

        whenever(
            service.getAvailability(CATALOG_SESSION_ID)
        ).thenThrow(
            SessionNotFoundException(CATALOG_SESSION_ID)
        )

        val result = authenticatedRequest("CUSTOMER")

        verifyProblem(
            result,
            404,
            "not-found"
        )

        verify(service).getAvailability(CATALOG_SESSION_ID)
    }
}