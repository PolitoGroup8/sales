package it.polito.wa2.group8.sales.controllers

import it.polito.wa2.group8.sales.controllers.dto.HoldResponse
import it.polito.wa2.group8.sales.controllers.dto.toResponse
import it.polito.wa2.group8.sales.exceptions.InvalidSeatSelectionException
import it.polito.wa2.group8.sales.services.HoldServiceI
import jakarta.servlet.http.HttpServletRequest
import tools.jackson.databind.JsonNode
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*
import java.net.URI
import java.util.UUID

@RestController
@RequestMapping("/api/v1")
class HoldController(
    private val holdService: HoldServiceI
) {

    @PostMapping(
        "/sessions/{sessionId}/holds",
        consumes = [MediaType.APPLICATION_JSON_VALUE]
    )
    fun createHold(
        @PathVariable("sessionId") sessionId: String,
        @RequestBody body: JsonNode,
        request: HttpServletRequest
    ): ResponseEntity<HoldResponse> {

        val customerId = requireCustomer(request)
        val session = resourceId(sessionId)
        val seatIds = parseSeatIds(body)

        val result = holdService.createHoldWithDetails(
            session,
            customerId,
            seatIds
        )

        val location = URI.create(
            "/api/v1/holds/${result.holdId}"
        )

        return ResponseEntity
            .created(location)
            .body(result.toResponse())
    }

    @GetMapping("/holds/{holdId}")
    fun getHold(
        @PathVariable("holdId") holdId: String,
        request: HttpServletRequest
    ): HoldResponse {

        val customerId = requireCustomer(request)

        return holdService.getHold(
            resourceId(holdId),
            customerId
        ).toResponse()
    }

    @DeleteMapping("/holds/{holdId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun releaseHold(
        @PathVariable("holdId") holdId: String,
        request: HttpServletRequest
    ) {

        val customerId = requireCustomer(request)

        holdService.releaseHold(
            resourceId(holdId),
            customerId
        )
    }

    private fun requireCustomer(
        request: HttpServletRequest
    ): UUID {

        val principal = request.userPrincipal
            ?: throw ApiException(
                HttpStatus.UNAUTHORIZED,
                "unauthenticated"
            )

        if (!request.isUserInRole("CUSTOMER")) {
            throw ApiException(
                HttpStatus.FORBIDDEN,
                "forbidden"
            )
        }

        return parseUuid(principal.name)
            ?: throw ApiException(
                HttpStatus.UNAUTHORIZED,
                "unauthenticated"
            )
    }

    private fun parseUuid(value: String): UUID? =
        runCatching {
            UUID.fromString(value)
        }.getOrNull()?.takeIf {
            it.toString().equals(value, ignoreCase = true)
        }

    private fun resourceId(value: String): UUID =
        parseUuid(value)
            ?: throw ApiException(
                HttpStatus.NOT_FOUND,
                "not-found"
            )

    private fun parseSeatIds(
        body: JsonNode
    ): List<UUID> {

        val seats = body.path("seatIds")

        if (!body.isObject ||
            body.size() != 1 ||
            !seats.isArray
        ) {
            throw ApiException(
                HttpStatus.BAD_REQUEST,
                "malformed-request"
            )
        }

        return seats.values().map { seat ->

            if (!seat.isString) {
                throw ApiException(
                    HttpStatus.BAD_REQUEST,
                    "malformed-request"
                )
            }

            parseUuid(seat.stringValue())
                ?: throw InvalidSeatSelectionException(
                    "Invalid seat identifier"
                )
        }
    }
}