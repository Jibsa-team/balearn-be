package com.jipsa.balearn.domain.mission_clear

import com.jipsa.balearn.database.mission_clear.repository.MissionScoreJobRepository
import com.jipsa.balearn.domain.team_user.TeamUser
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

@Component
class MissionClearScore(
    private val jobs: MissionScoreJobRepository,
    private val worker: MissionScoreWorker
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    @Transactional(propagation = Propagation.MANDATORY)
    fun record(teamUser: TeamUser, change: Int) {
        if (change == 0) return
        val memberId = teamUser.id.value
        // The mission transaction already holds this membership row, ordering job IDs for that member.
        jobs.enqueue(teamUser.team.id.value, memberId, change * 50)
        TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
            override fun afterCommit() {
                try {
                    worker.processOne(memberId)
                } catch (exception: RuntimeException) {
                    logger.warn("Mission score remains queued after commit ({})", exception.javaClass.simpleName)
                }
            }
        })
    }
}
