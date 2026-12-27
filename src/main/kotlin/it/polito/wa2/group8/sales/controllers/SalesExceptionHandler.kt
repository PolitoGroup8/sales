package it.polito.wa2.group8.sales.controllers

import it.polito.wa2.group8.sales.exceptions.*
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ProblemDetail
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.core.AuthenticationException
import org.springframework.web.HttpMediaTypeNotSupportedException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import java.net.URI

class ApiException(
    val status: HttpStatus,
    val code: String
) : RuntimeException(code)

@RestControllerAdvice
class SalesExceptionHandler {

    @ExceptionHandler(ApiException::class)
    fun apiException(ex: ApiException) =
        problem(ex.status, ex.code)

    // Token missing, expired or not valid (from SecurityConfig)
    @ExceptionHandler(AuthenticationException::class)
    fun unauthenticated() =
        problem(HttpStatus.UNAUTHORIZED, "unauthenticated")

    // Valid token, wrong role (from SecurityConfig)
    @ExceptionHandler(AccessDeniedException::class)
    fun forbidden() =
        problem(HttpStatus.FORBIDDEN, "forbidden")

    @ExceptionHandler(
        SessionNotFoundException::class,
        HoldNotFoundException::class,
        OrderNotFoundException::class
    )
    fun notFound() =
        problem(HttpStatus.NOT_FOUND, "not-found")

    @ExceptionHandler(SeatsUnavailableException::class)
    fun seatsUnavailable() =
        problem(HttpStatus.CONFLICT, "seats-unavailable")

    @ExceptionHandler(SalesNotOpenException::class)
    fun salesNotOpen() =
        problem(HttpStatus.CONFLICT, "sales-not-open")

    @ExceptionHandler(HoldAlreadyConvertedException::class)
    fun holdAlreadyConverted() =
        problem(
            HttpStatus.CONFLICT,
            "hold-already-converted"
        )

    @ExceptionHandler(HoldExpiredException::class)
    fun holdExpired() = problem(HttpStatus.CONFLICT, "hold-expired")

    @ExceptionHandler(HoldReleasedException::class)
    fun holdReleased() = problem(HttpStatus.CONFLICT, "hold-released")

    @ExceptionHandler(OrderNotPayableException::class)
    fun orderNotPayable() = problem(HttpStatus.CONFLICT, "order-not-payable")

    @ExceptionHandler(OrderCreationInProgressException::class)
    fun creationInProgress() = problem(HttpStatus.CONFLICT, "order-creation-in-progress")

    @ExceptionHandler(IdempotencyKeyReuseException::class)
    fun keyReuse() = problem(HttpStatus.UNPROCESSABLE_CONTENT, "idempotency-key-reuse")

    @ExceptionHandler(InvalidOrderRequestException::class)
    fun invalidOrder(ex: InvalidOrderRequestException) =
        problem(HttpStatus.UNPROCESSABLE_CONTENT, "validation", ex.errors)

    @ExceptionHandler(InvalidSeatSelectionException::class)
    fun invalidSeats() =
        problem(
            HttpStatus.UNPROCESSABLE_CONTENT,
            "validation",
            mapOf("seatIds" to "Invalid seat selection.")
        )

    @ExceptionHandler(MaxSeatsExceededException::class)
    fun maxSeatsExceeded() =
        problem(
            HttpStatus.UNPROCESSABLE_CONTENT,
            "max-seats-exceeded",
            mapOf("seatIds" to "The requested seat count exceeds this event limit.")
        )

    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun malformedRequest() =
        problem(
            HttpStatus.BAD_REQUEST,
            "malformed-request"
        )

    @ExceptionHandler(HttpMediaTypeNotSupportedException::class)
    fun unsupportedMediaType() =
        problem(
            HttpStatus.UNSUPPORTED_MEDIA_TYPE,
            "unsupported-media-type"
        )
}

internal fun problem(
    status: HttpStatus,
    code: String,
    errors: Map<String, String> = emptyMap()
): ResponseEntity<ProblemDetail> {

    val body = ProblemDetail.forStatus(status).apply {

        type = URI.create(
            "https://tickets.example.com/problems/$code"
        )

        title = code.replace("-", " ")

        setProperty("code", code)

        if (errors.isNotEmpty()) {
            setProperty("errors", errors.map { (field, message) ->
                mapOf("field" to field, "message" to message)
            })
        }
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
