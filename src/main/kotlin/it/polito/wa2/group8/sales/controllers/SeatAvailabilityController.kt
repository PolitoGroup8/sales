package it.polito.wa2.group8.sales.controllers

import it.polito.wa2.group8.sales.exceptions.SessionNotFoundException
import it.polito.wa2.group8.sales.services.impl.SeatAvailabilityService
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ProblemDetail
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*
import java.net.URI
import java.util.UUID

@RestController
@RequestMapping("/api/v1/sessions")
class SeatAvailabilityController(
    private val availabilityService: SeatAvailabilityService
) {

    private val allowedRoles = setOf(
        "CUSTOMER",
        "ORGANIZER",
        "GATE_STAFF"
    )

    @GetMapping("/{sessionId}/seats/availability")
    fun getSessionAvailability(
        @PathVariable("sessionId") sessionId: String,
        request: HttpServletRequest
    ): ResponseEntity<*> {

        if (request.userPrincipal == null) {
            return problem(
                HttpStatus.UNAUTHORIZED,
                "unauthenticated"
            )
        }

        if (allowedRoles.none(request::isUserInRole)) {
            return problem(
                HttpStatus.FORBIDDEN,
                "forbidden"
            )
        }

        val id = runCatching {
            UUID.fromString(sessionId)
        }.getOrNull()
            ?.takeIf {
                it.toString().equals(sessionId, ignoreCase = true)
            }
            ?: return problem(
                HttpStatus.NOT_FOUND,
                "not-found"
            )

        return ResponseEntity.ok(
            availabilityService.getAvailability(id)
        )
    }

    @ExceptionHandler(SessionNotFoundException::class)
    fun sessionNotFound(): ResponseEntity<ProblemDetail> =
        problem(HttpStatus.NOT_FOUND, "not-found")

    private fun problem(
        status: HttpStatus,
        code: String
    ): ResponseEntity<ProblemDetail> {

        val body = ProblemDetail.forStatus(status).apply {
            type = URI.create(
                "https://tickets.example.com/problems/$code"
            )
            title = code.replace("-", " ")
            setProperty("code", code)
        }

        val response = ResponseEntity.status(status)
            .contentType(MediaType.APPLICATION_PROBLEM_JSON)

        if (status == HttpStatus.UNAUTHORIZED) {
            response.header(
                HttpHeaders.WWW_AUTHENTICATE,
                "Bearer"
            )
        }

        return response.body(body)
    }
}