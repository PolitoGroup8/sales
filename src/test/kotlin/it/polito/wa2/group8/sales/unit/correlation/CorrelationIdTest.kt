package it.polito.wa2.group8.sales.unit.correlation

import it.polito.wa2.group8.sales.correlation.CorrelationId
import it.polito.wa2.group8.sales.correlation.CorrelationIdFilter
import jakarta.servlet.FilterChain
import jakarta.servlet.ServletException
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.slf4j.MDC
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Unit test: no Spring, no Docker. */
class CorrelationIdTest {

    @Test
    fun `an acceptable id is kept`() {
        assertEquals("purchase-42_a.b", CorrelationId.orNew("purchase-42_a.b"))
    }

    @Test
    fun `a missing or unacceptable id is replaced by a new one`() {
        val tooLong = "a".repeat(CorrelationId.MAX_LENGTH + 1)
        listOf(null, "", " ", "two words", "x\nINFO a forged log line", tooLong).forEach {
            UUID.fromString(CorrelationId.orNew(it)) // throws if it is not a UUID
        }
    }

    @Test
    fun `the id is in the MDC only while the block runs, even if it fails`() {
        CorrelationId.with("corr-1") { assertEquals("corr-1", MDC.get(CorrelationId.MDC_KEY)) }
        assertNull(MDC.get(CorrelationId.MDC_KEY))

        assertThrows<IllegalStateException> { CorrelationId.with("corr-2") { error("failed") } }
        assertNull(MDC.get(CorrelationId.MDC_KEY))
    }

    @Test
    fun `an HTTP request is handled with its id, which is also in the response`() {
        var during: String? = null
        val chain = FilterChain { _, _ -> during = CorrelationId.current() }

        fun responseTo(received: String?): String? {
            val request = MockHttpServletRequest()
            if (received != null) request.addHeader(CorrelationId.HEADER, received)
            val response = MockHttpServletResponse()
            CorrelationIdFilter().doFilter(request, response, chain)
            return response.getHeader(CorrelationId.HEADER)
        }

        assertEquals("corr-http-1", responseTo("corr-http-1"))
        assertEquals("corr-http-1", during)

        val created = responseTo(null)
        UUID.fromString(created)
        assertEquals(created, during)
    }

    @Test
    @ExtendWith(OutputCaptureExtension::class)
    fun `an unexpected error is logged and passed on`(output: CapturedOutput) {
        val response = MockHttpServletResponse()
        val failing = FilterChain { _, _ -> throw ServletException(IllegalStateException("secret detail")) }

        assertThrows<ServletException> {
            CorrelationIdFilter().doFilter(MockHttpServletRequest("POST", "/api/x"), response, failing)
        }

        assertTrue("POST /api/x failed: IllegalStateException" in output.all)
        UUID.fromString(response.getHeader(CorrelationId.HEADER))
        assertNull(MDC.get(CorrelationId.MDC_KEY))
    }
}
