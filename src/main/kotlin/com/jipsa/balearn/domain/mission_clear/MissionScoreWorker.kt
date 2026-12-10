package com.jipsa.balearn.domain.mission_clear

import com.jipsa.balearn.database.mission_clear.repository.MissionScoreJobRepository
import com.jipsa.balearn.infra.redis.repository.MissionScoreRedis
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate

@Component
class MissionScoreWorker(
    private val jobs: MissionScoreJobRepository,
    private val scores: MissionScoreRedis,
    transactionManager: PlatformTransactionManager
) {
    private val logger = LoggerFactory.getLogger(javaClass)
    private val transaction = TransactionTemplate(transactionManager).apply {
        propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
        isolationLevel = TransactionDefinition.ISOLATION_READ_COMMITTED
    }

    @Scheduled(
        fixedDelayString = "\${balearn.mission.score-retry-interval-ms:5000}",
        initialDelayString = "\${balearn.mission.score-retry-interval-ms:5000}",
        scheduler = "missionScoreScheduler"
    )
    fun processPending() {
        repeat(25) {
            if (!processOne()) return
        }
    }

    fun processOne(memberId: Long? = null): Boolean = transaction.execute {
        val job = jobs.lockNextReady(memberId) ?: return@execute false
        try {
            scores.apply(job)
        } catch (exception: RuntimeException) {
            jobs.postpone(job.id)
            logger.warn("Mission score job {} will retry ({})", job.id, exception.javaClass.simpleName)
            return@execute true
        }
        jobs.delete(job)
        true
    } == true
}
