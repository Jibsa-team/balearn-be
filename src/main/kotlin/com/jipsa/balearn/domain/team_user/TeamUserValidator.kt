package com.jipsa.balearn.domain.team_user

import com.jipsa.balearn.domain.team.TeamId
import com.jipsa.balearn.domain.team_user.exception.CustomTeamUserException
import com.jipsa.balearn.domain.user.UserId
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

@Component
class TeamUserValidator(
    private val teamUserRepository: TeamUserRepository
) {
    fun isExistTeamUser(teamId: TeamId, userId: UserId) {
        if (teamUserRepository.existsByTeamIdAndUserId(teamId, userId)) {
            throw CustomTeamUserException.TeamUserAlreadyExistException
        }
    }

    @Transactional(readOnly = true)
    fun validTeamUser(teamId: TeamId, userId: UserId) {
        requireActive(teamUserRepository.findByTeamIdAndUserId(teamId, userId))
    }

    @Transactional
    fun validTeamUserForUpdate(teamId: TeamId, userId: UserId): TeamUser =
        requireActive(teamUserRepository.findForUpdate(teamId, userId))

    private fun requireActive(member: TeamUser?): TeamUser =
        member?.takeUnless { it.profile.role == TeamUserRole.EX_MEMBER }
            ?: throw CustomTeamUserException.TeamUserNotValidException

    @Transactional(readOnly = true)
    fun validLeader(teamId: TeamId, userId: UserId) {
        val membership = teamUserRepository.findByTeamIdAndUserId(teamId, userId)
            ?: throw CustomTeamUserException.TeamUserPermissionDeniedException
        membership.isLeader()
    }

    @Transactional(readOnly = true)
    fun validOwner(teamId: TeamId, userId: UserId) {
        val membership = teamUserRepository.findByTeamIdAndUserId(teamId, userId)
            ?: throw CustomTeamUserException.TeamUserPermissionDeniedException
        membership.isOwner()
    }

    fun isExistTeamOwner(userId: UserId) {
        if (teamUserRepository.existsByUserIdAndRole(userId, TeamUserRole.OWNER)) {
            throw CustomTeamUserException.OwnerCannotLeaveException
        }
    }

    fun isOwner(teamId: TeamId, userId: UserId) {
        if (teamUserRepository.existsByTeamIdAndUserIdAndRole(teamId, userId, TeamUserRole.OWNER)) {
            throw CustomTeamUserException.OwnerCannotLeaveException
        }
    }
}
