package com.jipsa.balearn.infra.observability

import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@SpringBootTest(properties = [
    "balearn.metrics.enabled=true",
    "management.prometheus.metrics.export.enabled=true",
    "management.endpoints.web.exposure.include=health,prometheus",
])
@AutoConfigureMockMvc
@ActiveProfiles("dev", "cluster")
class ObservabilityIntegrationTests @Autowired constructor(
    private val mvc: MockMvc,
    private val queueMetrics: QueueMetrics,
) {
    @Test
    fun `Prometheus collects both shared queues and a snapshot timestamp`() {
        queueMetrics.refresh()
        val content = mvc.perform(get("/actuator/prometheus"))
            .andExpect(status().isOk)
            .andReturn().response.contentAsString

        assertContains(content, """balearn_queue_pending{queue="mission_score"}""")
        assertContains(content, """balearn_queue_pending{queue="file_cleanup"}""")
        assertContains(content, "balearn_queue_snapshot_unixtime")
        val timestamp = content.lineSequence()
            .first { it.startsWith("balearn_queue_snapshot_unixtime ") }
            .substringAfter(' ').toDouble()
        assertTrue(timestamp > 0)
    }

    @Test
    fun `health probe preserves a valid request ID and replaces arbitrary input`() {
        val validId = "93bdcba1-b00f-4f74-aaf0-576e2ce261ac"
        mvc.perform(get("/actuator/health").header("X-Request-Id", validId))
            .andExpect(status().isOk)
            .andExpect(header().string("X-Request-Id", validId))
        val replacement = mvc.perform(get("/actuator/health").header("X-Request-Id", "private input"))
            .andReturn().response.getHeader("X-Request-Id")
        assertEquals(36, replacement?.length)
    }
}
