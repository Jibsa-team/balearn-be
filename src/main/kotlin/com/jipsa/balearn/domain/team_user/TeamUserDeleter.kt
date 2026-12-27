package com.jipsa.balearn.domain.team_user

import com.jipsa.balearn.domain.team.TeamId
import com.jipsa.balearn.domain.user.UserId
import com.jipsa.balearn.infra.redis.repository.RedisRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

@Component
@Transactional
class TeamUserDeleter(
    private val teamUserRepository: TeamUserRepository,
    private val redisRepository: RedisRepository
) {
    private val logger = LoggerFactory.getLogger(TeamUserDeleter::class.java)

    fun delete(teamUserId: TeamUserId) {
        teamUserRepository.findById(teamUserId)?.let { delete(it) }
    }

    fun delete(teamUser: TeamUser) {
        teamUserRepository.delete(teamUser)
        invalidateAfterCommit(listOf(teamUser))
    }

    fun deleteBy(teamId: TeamId) {
        val members = teamUserRepository.findByTeamId(teamId)
        teamUserRepository.deleteByTeamId(teamId)
        invalidateAfterCommit(members)
    }

    fun deleteBy(userId: UserId) {
        val members = teamUserRepository.findByUserId(userId)
        teamUserRepository.deleteByUserId(userId)
        invalidateAfterCommit(members)
    }

    private fun invalidateAfterCommit(members: List<TeamUser>) {
        TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
            override fun afterCommit() {
                for (member in members) {
                    try {
                        redisRepository.deleteTeamUserCache(member)
                    } catch (ex: RuntimeException) {
                        // Membership checks use the database even if cache cleanup fails.
                        logger.warn("Membership cache cleanup failed after commit: {}", ex.javaClass.simpleName)
                    }
                }
            }
        })
    }
}
