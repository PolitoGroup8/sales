package it.polito.wa2.group8.sales.controllers

import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import java.util.UUID

internal fun requireCustomer(
    request: HttpServletRequest
): UUID {

    val customerId = request.userPrincipal?.name?.let(::parseUuid)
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

    return customerId
}

internal fun parseUuid(value: String): UUID? =
    runCatching {
        UUID.fromString(value)
    }.getOrNull()?.takeIf {
        it.toString().equals(value, ignoreCase = true)
    }

internal fun resourceId(value: String): UUID =
    parseUuid(value)
        ?: throw ApiException(
            HttpStatus.NOT_FOUND,
            "not-found"
        )
