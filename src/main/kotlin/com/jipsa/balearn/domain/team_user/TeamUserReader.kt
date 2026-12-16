package com.jipsa.balearn.domain.team_user

import com.jipsa.balearn.domain.team.TeamId
import com.jipsa.balearn.domain.team_user.exception.CustomTeamUserException
import com.jipsa.balearn.domain.user.UserId
import com.jipsa.balearn.infra.redis.repository.RedisRepository
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

@Component
class TeamUserReader(
    private val teamUserRepository: TeamUserRepository,
    private val redisRepository: RedisRepository
) {
    fun read(teamUserId: TeamUserId): TeamUser {

        redisRepository.getTeamUser(teamUserId)?.let {
            return it
        }

        return teamUserRepository.findById(teamUserId)?.let {
            redisRepository.cacheTeamUser(it)
            it
        } ?: throw CustomTeamUserException.TeamUserNotFoundException
    }

    fun readBy(teamId: TeamId, teamUserId: TeamUserId): TeamUser {
        return read(teamUserId).takeIf { it.team.id == teamId }
            ?: throw CustomTeamUserException.TeamUserNotFoundException
    }

    fun readBy(teamId: TeamId): List<TeamUser> {
        return teamUserRepository.findByTeamId(teamId).onEach(redisRepository::cacheTeamUser)
    }

    fun readBy(userId: UserId): List<TeamUser> {
        return teamUserRepository.findByUserId(userId).onEach(redisRepository::cacheTeamUser)
    }

    fun readForUpdate(teamId: TeamId, userId: UserId): TeamUser =
        teamUserRepository.findForUpdate(teamId, userId)
            ?: throw CustomTeamUserException.TeamUserNotFoundException

    fun readForUpdate(teamId: TeamId, teamUserId: TeamUserId): TeamUser =
        teamUserRepository.findForUpdate(teamId, teamUserId)
            ?: throw CustomTeamUserException.TeamUserNotFoundException

    @Transactional(readOnly = true)
    fun readCurrentMember(teamId: TeamId, userId: UserId): TeamUser =
        teamUserRepository.findByTeamIdAndUserId(teamId, userId)
            ?: throw CustomTeamUserException.TeamUserNotValidException

    fun readBy(teamId: TeamId, userId: UserId): TeamUser {
        return redisRepository.getTeamUserByTeamIdAndUserId(teamId, userId)?.let {
            redisRepository.getTeamUser(it) ?: teamUserRepository.findById(it)?.let { teamUser ->
                redisRepository.cacheTeamUser(teamUser)
                teamUser
            }
        } ?: teamUserRepository.findByTeamIdAndUserId(teamId, userId)?.let {
            redisRepository.cacheTeamUser(it)
            it
        }
        ?: throw CustomTeamUserException.TeamUserNotFoundException
    }
}
