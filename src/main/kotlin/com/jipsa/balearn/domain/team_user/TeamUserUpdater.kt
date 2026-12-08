package com.jipsa.balearn.domain.team_user

import com.jipsa.balearn.infra.redis.repository.RedisRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

@Component
class TeamUserUpdater(
    private val teamUserRepository: TeamUserRepository,
    private val redisRepository: RedisRepository
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    fun update(teamUser: TeamUser, nickname: String?, profileImageUrl: String?): TeamUser {
        teamUser.updateProfile(nickname, profileImageUrl)
        return save(teamUser)
    }

    fun update(teamUser: TeamUser, role: TeamUserRole): TeamUser {
        teamUser.changeRole(role)
        return save(teamUser)
    }

    private fun save(teamUser: TeamUser): TeamUser {
        val saved = teamUserRepository.save(teamUser)
        TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
            override fun afterCommit() {
                try {
                    redisRepository.deleteTeamUserCache(saved)
                } catch (exception: RuntimeException) {
                    logger.warn("Could not invalidate a team member profile after commit", exception)
                }
            }
        })
        return saved
    }
}
