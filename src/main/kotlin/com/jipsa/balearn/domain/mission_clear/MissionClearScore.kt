package com.jipsa.balearn.domain.mission_clear

import com.jipsa.balearn.domain.team_user.TeamUser
import com.jipsa.balearn.infra.redis.repository.RedisRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

@Component
class MissionClearScore(private val redisRepository: RedisRepository) {
    private val logger = LoggerFactory.getLogger(javaClass)

    fun applyAfterCommit(teamUser: TeamUser, change: Int) {
        if (change == 0) return
        val key = redisRepository.generateLeaderboardKey(teamUser.team.id.value)
        val member = teamUser.id.value.toString()
        TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
            override fun afterCommit() {
                try {
                    redisRepository.addZSetScore(key, member, change * 50.0)
                } catch (exception: RuntimeException) {
                    logger.error("Could not update the leaderboard for team member {}", member, exception)
                }
            }
        })
    }
}
