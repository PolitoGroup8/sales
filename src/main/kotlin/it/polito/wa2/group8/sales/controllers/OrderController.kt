package it.polito.wa2.group8.sales.controllers

import it.polito.wa2.group8.sales.controllers.dto.OrderResponse
import it.polito.wa2.group8.sales.controllers.dto.toResponse
import it.polito.wa2.group8.sales.services.OrderServiceI
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.CacheControl
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1/orders")
class OrderController(private val orderService: OrderServiceI) {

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
}
