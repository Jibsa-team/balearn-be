package com.jipsa.balearn.api.global.api

import com.jipsa.balearn.common.security.ExceptionHandlerFilter
import jakarta.servlet.FilterChain
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

@ExtendWith(OutputCaptureExtension::class)
class RequestFailurePrivacyTests {
    private val internalDetail = "synthetic private request data"

    @Test
    fun `unexpected controller exceptions log their type without logging the message or cause`(output: CapturedOutput) {
        val error = IllegalStateException(internalDetail, IllegalArgumentException(internalDetail))
        val response = GlobalExceptionHandler().handleException(error, MockHttpServletRequest())

        assertEquals(500, response.statusCode.value())
        assertEquals("INTERNAL_SERVER_ERROR", response.body?.responseCode)
        assertContains(output.out, "Unhandled request failure (IllegalStateException)")
        assertFalse(internalDetail in output.all)
    }

    @Test
    fun `unexpected filter exceptions retain a generic response and redact internal detail`(output: CapturedOutput) {
        val response = MockHttpServletResponse()

        ExceptionHandlerFilter().doFilter(MockHttpServletRequest(), response, FilterChain { _, _ ->
            throw IllegalStateException(internalDetail)
        })

        assertEquals(500, response.status)
        assertContains(response.contentAsString, "INTERNAL_SERVER_ERROR")
        assertContains(output.out, "Request filter failed (IllegalStateException)")
        assertFalse(internalDetail in response.contentAsString)
        assertFalse(internalDetail in output.all)
    }
}
