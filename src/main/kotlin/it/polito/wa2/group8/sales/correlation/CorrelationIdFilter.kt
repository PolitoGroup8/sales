package it.polito.wa2.group8.sales.correlation

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter

/**
 * HTTP requests: takes the correlation id from the X-Correlation-Id header, or creates it, puts
 * it in the logs of the request and returns it in the response, so the caller can quote it.
 * First of all the filters, so that the log lines of the others have it too.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class CorrelationIdFilter : OncePerRequestFilter() {

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        val id = CorrelationId.orNew(request.getHeader(CorrelationId.HEADER))
        response.setHeader(CorrelationId.HEADER, id)
        CorrelationId.with(id) {
            try {
                chain.doFilter(request, response)
            } catch (ex: Exception) {
                // Tomcat logs the stack trace of an unexpected error after this filter, when the
                // id is gone: this line, just before it, tells which request failed.
                logger.error("${request.method} ${request.requestURI} failed: ${(ex.cause ?: ex).javaClass.simpleName}")
                throw ex
            }
        }
    }
}
