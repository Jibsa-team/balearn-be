package com.jipsa.balearn.domain.team_user

import com.jipsa.balearn.common.dto.File
import com.jipsa.balearn.domain.team.TeamId
import com.jipsa.balearn.domain.team_user.exception.CustomTeamUserException
import com.jipsa.balearn.domain.user.UserId
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class TeamUserService(
    private val teamUserReader: TeamUserReader,
    private val teamUserValidator: TeamUserValidator,
    private val teamUserUpdater: TeamUserUpdater,
    private val teamUserImageAppender: TeamUserImageAppender,
    private val teamUserDeleter: TeamUserDeleter
) {
    fun readTeamUser(teamId: TeamId, userId: UserId): TeamUser {
        return teamUserReader.readBy(teamId, userId)
    }

    fun readTeamUser(teamId: TeamId, userId: UserId, teamUserId: TeamUserId): TeamUser {
        teamUserValidator.validTeamUser(teamId, userId)
        return teamUserReader.readBy(teamId, teamUserId)
    }

    @Transactional
    fun updateTeamUser(userId: UserId, teamId: TeamId, nickname: String?, image: File?): TeamUser {
        val teamUser = teamUserReader.readForUpdate(teamId, userId)
        val profileImgUrl = image?.let { teamUserImageAppender.append(image) }
        return teamUserUpdater.update(
            teamUser = teamUser,
            nickname = nickname,
            profileImageUrl = profileImgUrl
        )
    }

    @Transactional
    fun changeRole(userId: UserId, teamId: TeamId, teamUserId: TeamUserId, role: TeamUserRole): TeamUser {
        require(role == TeamUserRole.LEADER || role == TeamUserRole.MEMBER)
        readOperatorForUpdate(teamId, userId).isOwner()
        return teamUserUpdater.update(readAssignableMemberForUpdate(teamId, teamUserId), role)
    }

    @Transactional
    fun transferOwnership(userId: UserId, teamId: TeamId, teamUserId: TeamUserId): TeamUser {
        val owner = readOperatorForUpdate(teamId, userId)
        owner.isOwner()
        val successor = readAssignableMemberForUpdate(teamId, teamUserId)
        teamUserUpdater.update(successor, TeamUserRole.OWNER)
        return teamUserUpdater.update(owner, TeamUserRole.LEADER)
    }

    @Transactional
    fun deleteTeamUser(userId: UserId, teamId: TeamId) {
        deleteUnlessOwner(teamUserReader.readForUpdate(teamId, userId))
    }

    @Transactional
    fun deleteTeamUser(userId: UserId, teamId: TeamId, teamUserId: TeamUserId) {
        val operator = readOperatorForUpdate(teamId, userId)
        val role = operator.profile.role
        if (operator.id == teamUserId || (role != TeamUserRole.OWNER && role != TeamUserRole.LEADER)) {
            throw CustomTeamUserException.TeamUserPermissionDeniedException
        }
        val target = readAssignableMemberForUpdate(teamId, teamUserId)
        if (role == TeamUserRole.LEADER && target.profile.role != TeamUserRole.MEMBER) {
            throw CustomTeamUserException.TeamUserPermissionDeniedException
        }
        teamUserDeleter.delete(target)
    }

    private fun readOperatorForUpdate(teamId: TeamId, userId: UserId): TeamUser =
        try {
            teamUserReader.readForUpdate(teamId, userId)
        } catch (exception: CustomTeamUserException.TeamUserNotFoundException) {
            throw CustomTeamUserException.TeamUserPermissionDeniedException
        }

    private fun readAssignableMemberForUpdate(teamId: TeamId, teamUserId: TeamUserId): TeamUser {
        val member = teamUserReader.readForUpdate(teamId, teamUserId)
        return when (member.profile.role) {
            TeamUserRole.OWNER -> throw CustomTeamUserException.OwnerCannotBeModifiedException
            TeamUserRole.EX_MEMBER -> throw CustomTeamUserException.TeamUserNotFoundException
            else -> member
        }
    }

    private fun deleteUnlessOwner(teamUser: TeamUser) {
        if (teamUser.profile.role == TeamUserRole.OWNER) {
            throw CustomTeamUserException.OwnerCannotLeaveException
        }
        teamUserDeleter.delete(teamUser)
    }
}
