package it.polito.wa2.group8.sales.controllers

import it.polito.wa2.group8.sales.controllers.dto.OrderPageResponse
import it.polito.wa2.group8.sales.controllers.dto.OrderResponse
import it.polito.wa2.group8.sales.controllers.dto.toResponse
import it.polito.wa2.group8.sales.domain.CustomerContact
import it.polito.wa2.group8.sales.domain.OrderCreationRequest
import it.polito.wa2.group8.sales.domain.OrderCreationResult
import it.polito.wa2.group8.sales.exceptions.InvalidOrderRequestException
import it.polito.wa2.group8.sales.services.OrderCreationServiceI
import it.polito.wa2.group8.sales.services.OrderServiceI
import it.polito.wa2.group8.sales.services.impl.OrderPaymentService
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.CacheControl
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.JsonNode
import java.net.URI

@RestController
@RequestMapping("/api/v1/orders")
class OrderController(
    private val orderService: OrderServiceI,
    private val creationService: OrderCreationServiceI,
    private val paymentService: OrderPaymentService
) {

    @PostMapping(consumes = [MediaType.APPLICATION_JSON_VALUE])
    fun createOrder(
        @RequestBody body: JsonNode,
        request: HttpServletRequest
    ): ResponseEntity<OrderCreationResult> {
        val customerId = requireCustomer(request)
        val key = request.getHeaders("Idempotency-Key").asSequence().singleOrNull() ?: malformed()
        val result = creationService.createOrder(customerId, key, parseOrder(body))

        // A retry must return the original checkout response even if the order has since been paid.
        return ResponseEntity.created(URI.create("/api/v1/orders/${result.orderId}"))
            .cacheControl(CacheControl.noStore())
            .body(result)
    }

    @GetMapping
    fun listOrders(request: HttpServletRequest): ResponseEntity<OrderPageResponse> {
        val customerId = requireCustomer(request)
        val limit = request.singleParameter("limit")?.let { it.toIntOrNull() ?: malformed() } ?: 20
        val cursor = request.singleParameter("cursor")?.let { parseUuid(it) ?: malformed() }
        val page = orderService.listOrders(customerId, limit, cursor)

        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(page.toResponse())
    }

    @GetMapping("/{orderId}")
    fun getOrder(
        @PathVariable("orderId") orderId: String,
        request: HttpServletRequest
    ): ResponseEntity<OrderResponse> {
        val customerId = requireCustomer(request)
        val order = orderService.getOrder(resourceId(orderId), customerId)
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(order.toResponse())
    }

    /** Starts the payment or recovers the one already started: repeating the request is safe. */
    @PostMapping("/{orderId}/payments")
    fun startPayment(
        @PathVariable("orderId") orderId: String,
        request: HttpServletRequest
    ): ResponseEntity<OrderResponse> {
        val customerId = requireCustomer(request)
        val result = paymentService.startPayment(resourceId(orderId), customerId)

        val response = if (result.payment?.isReady == true) {
            ResponseEntity.ok()
        } else {
            ResponseEntity.accepted()
                .location(URI.create("/api/v1/orders/${result.order.orderId}"))
                .header(HttpHeaders.RETRY_AFTER, "2")
        }
        return response
            .cacheControl(CacheControl.noStore())
            .body(result.order.toResponse(result.payment))
    }

    private fun parseOrder(body: JsonNode): OrderCreationRequest {
        val hold = body.path("holdId")
        val contact = body.path("customerContact")
        val email = contact.path("email")
        if (!body.isObject || body.size() != 2 || !hold.isString || !contact.isObject) malformed()
        if (!email.isString || contact.propertyNames().any { it != "email" && it != "name" }) malformed()
        val name = contact.get("name")?.let {
            if (!it.isString) malformed()
            it.stringValue()
        }

        val holdId = parseUuid(hold.stringValue())
            ?: throw InvalidOrderRequestException("holdId", "A valid hold ID is required.")
        return OrderCreationRequest(holdId, CustomerContact(email.stringValue(), name))
    }

    private fun HttpServletRequest.singleParameter(name: String): String? =
        getParameterValues(name)?.let { it.singleOrNull() ?: malformed() }

    private fun malformed(): Nothing = throw ApiException(HttpStatus.BAD_REQUEST, "malformed-request")
}
