package com.jipsa.balearn.domain.team_user

import com.jipsa.balearn.domain.team.Team
import com.jipsa.balearn.domain.team.TeamId
import com.jipsa.balearn.domain.team.TeamInfo
import com.jipsa.balearn.domain.team_user.exception.CustomTeamUserException
import com.jipsa.balearn.domain.user.AuthProvider
import com.jipsa.balearn.domain.user.User
import com.jipsa.balearn.domain.user.UserId
import com.jipsa.balearn.domain.user.UserProfile
import com.jipsa.balearn.domain.user.UserProvider
import com.jipsa.balearn.infra.redis.repository.RedisRepository
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

class TeamUserAccessTests {
    private val membershipRepository = mock(TeamUserRepository::class.java)
    private val cache = mock(RedisRepository::class.java)
    private val updater = mock(TeamUserUpdater::class.java)
    private val deleter = mock(TeamUserDeleter::class.java)
    private val service = TeamUserService(
        TeamUserReader(membershipRepository, cache),
        TeamUserValidator(membershipRepository),
        updater,
        mock(TeamUserImageAppender::class.java),
        deleter
    )

    private val teamId = TeamId(1)
    private val owner = User(UserId(1), UserProfile("Owner", "owner@example.test"), UserProvider(AuthProvider.KAKAO, "owner"))
    private val member = User(UserId(2), UserProfile("Member", "member@example.test"), UserProvider(AuthProvider.KAKAO, "member"))

    @Test
    fun `the team owner can read a member from their own team`() {
        val ownerMembership = membership(1, teamId, owner, TeamUserRole.OWNER)
        val target = membership(2, teamId, member, TeamUserRole.MEMBER)
        `when`(membershipRepository.findByTeamIdAndUserId(teamId, owner.id))
            .thenReturn(membership(1, teamId, owner, TeamUserRole.OWNER))
        `when`(membershipRepository.findById(target.id)).thenReturn(target)

        assertSame(target, service.readTeamUser(teamId, ownerMembership.user.id, target.id))
    }

    @Test
    fun `a membership lookup only returns members of the requested team`() {
        val target = membership(2, TeamId(2), member, TeamUserRole.MEMBER)
        `when`(membershipRepository.findByTeamIdAndUserId(teamId, owner.id))
            .thenReturn(membership(1, teamId, owner, TeamUserRole.OWNER))
        `when`(membershipRepository.findById(target.id)).thenReturn(target)

        assertFailsWith<CustomTeamUserException.TeamUserNotFoundException> {
            service.readTeamUser(teamId, owner.id, target.id)
        }
    }

    @Test
    fun `membership changes stay within the administered team even with a cached target`() {
        val ownerMembership = membership(1, teamId, owner, TeamUserRole.OWNER)
        val target = membership(2, TeamId(2), member, TeamUserRole.MEMBER)
        `when`(membershipRepository.findForUpdate(teamId, owner.id)).thenReturn(ownerMembership)

        assertFailsWith<CustomTeamUserException.TeamUserNotFoundException> {
            service.changeRole(owner.id, teamId, target.id, TeamUserRole.LEADER)
        }
        assertFailsWith<CustomTeamUserException.TeamUserNotFoundException> {
            service.transferOwnership(owner.id, teamId, target.id)
        }
        assertFailsWith<CustomTeamUserException.TeamUserNotFoundException> {
            service.deleteTeamUser(owner.id, teamId, target.id)
        }
        verifyNoInteractions(cache, updater, deleter)
    }

    private fun membership(id: Long, teamId: TeamId, user: User, role: TeamUserRole): TeamUser {
        val team = Team(teamId, TeamInfo("Team", "Test team"))
        val profile = TeamUserProfile(user.userProfile.name, "/Avatar.png", role)
        return TeamUser(TeamUserId(id), profile, team, user)
    }
}
