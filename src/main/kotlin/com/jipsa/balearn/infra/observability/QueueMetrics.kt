package com.jipsa.balearn.infra.observability

import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Instant

@Component
@ConditionalOnProperty("balearn.metrics.enabled", havingValue = "true")
class QueueMetrics(private val jdbc: JdbcTemplate, registry: MeterRegistry) {
    private data class Queue(val pending: Double, val overdueSeconds: Double)
    private data class Snapshot(val queues: Map<String, Queue> = emptyMap(), val unixTime: Long = 0)

    private val logger = LoggerFactory.getLogger(javaClass)

    @Volatile
    private var snapshot = Snapshot()

    init {
        for (queue in listOf("mission_score", "file_cleanup")) {
            Gauge.builder("balearn.queue.pending", this) { it.snapshot.queues[queue]?.pending ?: Double.NaN }
                .tag("queue", queue).register(registry)
            Gauge.builder("balearn.queue.oldest.overdue.seconds", this) {
                it.snapshot.queues[queue]?.overdueSeconds ?: Double.NaN
            }.tag("queue", queue).register(registry)
        }
        Gauge.builder("balearn.queue.snapshot.unixtime", this) { it.snapshot.unixTime.toDouble() }
            .register(registry)
    }

    @Scheduled(fixedDelay = 60_000)
    fun refresh() {
        try {
            val queues = jdbc.query(
                """
                SELECT 'mission_score' AS queue, COUNT(*) AS pending,
                       GREATEST(0, COALESCE(TIMESTAMPDIFF(SECOND, MIN(next_attempt_at), UTC_TIMESTAMP()), 0)) AS overdue
                FROM mission_score_jobs
                UNION ALL
                SELECT 'file_cleanup' AS queue, COUNT(*) AS pending,
                       GREATEST(0, COALESCE(TIMESTAMPDIFF(SECOND, MIN(next_attempt_at), UTC_TIMESTAMP()), 0)) AS overdue
                FROM learning_file_cleanup_jobs
                """.trimIndent()
            ) { row, _ -> row.getString("queue") to Queue(row.getDouble("pending"), row.getDouble("overdue")) }
            snapshot = Snapshot(queues.toMap(), Instant.now().epochSecond)
        } catch (error: DataAccessException) {
            logger.warn("Queue metrics refresh failed ({})", error.javaClass.simpleName)
        }
    }
}
