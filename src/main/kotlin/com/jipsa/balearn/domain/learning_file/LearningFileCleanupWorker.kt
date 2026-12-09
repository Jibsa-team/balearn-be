package com.jipsa.balearn.domain.learning_file

import com.jipsa.balearn.database.learning_file.entity.LearningFileCleanupJob
import com.jipsa.balearn.database.learning_file.repository.LearningFileCleanupRepository
import com.jipsa.balearn.domain.storage.LearningFileObjectStore
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate

@Component
class LearningFileCleanupWorker(
    private val jobs: LearningFileCleanupRepository,
    private val objectStores: List<LearningFileObjectStore>,
    transactionManager: PlatformTransactionManager
) {
    private val logger = LoggerFactory.getLogger(javaClass)
    private val transaction = TransactionTemplate(transactionManager).apply {
        propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
        isolationLevel = TransactionDefinition.ISOLATION_READ_COMMITTED
    }

    @Scheduled(
        fixedDelayString = "\${balearn.storage.cleanup-interval-ms:30000}",
        initialDelayString = "\${balearn.storage.cleanup-interval-ms:30000}",
        scheduler = "learningFileCleanupScheduler"
    )
    fun processPending() {
        repeat(25) {
            val processed = transaction.execute {
                val job = jobs.lockNextReady() ?: return@execute false
                if (deleteObject(job)) jobs.delete(job) else jobs.postpone(job.fileId)
                true
            }
            if (processed != true) return
        }
    }

    private fun deleteObject(job: LearningFileCleanupJob): Boolean {
        try {
            if (objectStores.any { it.deleteLearningFile(job.fileUrl) }) return true
            logger.warn("No configured storage handles queued learning file {}", job.fileId)
        } catch (exception: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IllegalStateException("Learning file cleanup interrupted", exception)
        } catch (exception: Exception) {
            logger.warn("Learning file {} cleanup will retry ({})", job.fileId, exception.javaClass.simpleName)
        }
        return false
    }
}
