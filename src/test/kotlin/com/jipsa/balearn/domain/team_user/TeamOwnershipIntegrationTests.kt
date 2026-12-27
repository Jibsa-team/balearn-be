package com.jipsa.balearn.domain.team_user

import com.jipsa.balearn.database.chat.repository.ChatMembershipStore
import com.jipsa.balearn.domain.chat.Sender
import com.jipsa.balearn.database.team.entity.TeamEntity
import com.jipsa.balearn.database.team.entity.TeamInfoVO
import com.jipsa.balearn.database.team_user.entity.TeamUserEntity
import com.jipsa.balearn.database.team_user.entity.TeamUserProfileVO
import com.jipsa.balearn.database.user.entity.UserEntity
import com.jipsa.balearn.database.user.entity.UserProfileVO
import com.jipsa.balearn.database.user.entity.UserProviderVO
import com.jipsa.balearn.domain.team.TeamId
import com.jipsa.balearn.domain.team_user.exception.CustomTeamUserException
import com.jipsa.balearn.domain.user.AuthProvider
import com.jipsa.balearn.infra.redis.repository.RedisRepository
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.transaction.support.TransactionTemplate
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

@SpringBootTest
class TeamOwnershipIntegrationTests @Autowired constructor(
    private val chats: ChatMembershipStore,
    private val entityManager: EntityManager,
    private val transaction: TransactionTemplate,
    private val repository: TeamUserRepository,
    private val service: TeamUserService,
    private val deleter: TeamUserDeleter,
    private val validator: TeamUserValidator,
    private val redis: RedisRepository
) {
    @Test
    fun rollbackPreservesStoredAndCachedRoles() = withTeam { owner, successor, _ ->
        transaction.executeWithoutResult { status ->
            val previous = service.transferOwnership(owner.user.id, owner.team.id, successor.id)
            assertEquals(TeamUserRole.LEADER, previous.profile.role)
            entityManager.flush()
            status.setRollbackOnly()
        }

        val roles = roles(owner.team.id)
        assertEquals(TeamUserRole.OWNER, roles[owner.id])
        assertEquals(TeamUserRole.MEMBER, roles[successor.id])
        assertEquals(TeamUserRole.OWNER, redis.getTeamUser(owner.id)?.profile?.role)
        assertEquals(TeamUserRole.MEMBER, redis.getTeamUser(successor.id)?.profile?.role)
    }

    @Test
    fun onlyOneConcurrentTransferFromTheSameOwnerSucceeds() = withTeam { owner, first, second ->
        val start = CyclicBarrier(2)
        val executor = Executors.newFixedThreadPool(2)
        val promoted = try {
            listOf(first, second).map { target ->
                executor.submit<TeamUserId?> {
                    start.await(10, SECONDS)
                    try {
                        val previous = service.transferOwnership(owner.user.id, owner.team.id, target.id)
                        assertEquals(TeamUserRole.LEADER, previous.profile.role)
                        target.id
                    } catch (_: IllegalArgumentException) {
                        null
                    }
                }
            }.map { it.get(15, SECONDS) }.filterNotNull().single()
        } finally {
            executor.shutdownNow()
        }

        val roles = roles(owner.team.id)
        assertEquals(setOf(promoted), roles.filterValues { it == TeamUserRole.OWNER }.keys)
        assertEquals(TeamUserRole.LEADER, roles[owner.id])
        assertNull(redis.getTeamUser(owner.id))
        assertNull(redis.getTeamUser(promoted))
        assertFailsWith<IllegalArgumentException> { validator.validOwner(owner.team.id, owner.user.id) }
        val successor = listOf(first, second).single { it.id == promoted }
        validator.validOwner(owner.team.id, successor.user.id)
    }

    @Test
    fun `chat sender and recipient checks track committed changes without cached membership`() = withTeam { owner, member, _ ->
        val id = owner.team.id
        assertEquals(Sender.from(member), chats.sender(id, member.user.id))
        assertEquals(true, chats.isMember(id, member.user.id))
        assertEquals(false, chats.isMember(TeamId(-1), member.user.id))
        assertNull(chats.sender(TeamId(-1), member.user.id))
        try {
            transaction.executeWithoutResult {
                entityManager.createNativeQuery("UPDATE team_users SET role = 'EX_MEMBER' WHERE id = ?1")
                    .setParameter(1, member.id.value).executeUpdate()
            }
            assertFailsWith<CustomTeamUserException.TeamUserNotValidException> {
                validator.validTeamUser(id, member.user.id)
            }
            assertNull(chats.sender(id, member.user.id))
            assertEquals(false, chats.isMember(id, member.user.id))
        } finally {
            transaction.executeWithoutResult {
                entityManager.createNativeQuery("UPDATE team_users SET role = 'MEMBER' WHERE id = ?1")
                    .setParameter(1, member.id.value).executeUpdate()
            }
        }
    }

    @Test
    fun leaveAndRemovalClearIndexesEvenAfterDataExpires() = withTeam { owner, first, second ->
        val team = owner.team.id
        listOf(first, second).forEach { redis.delete(redis.generateTeamUserDataKey(it.id.value)) }
        service.deleteTeamUser(first.user.id, team)
        service.deleteTeamUser(owner.user.id, team, second.id)
        listOf(first, second).forEach {
            assertRevoked(it)
            // Simulate a late cache write or failed invalidation.
            redis.cacheTeamUser(it)
            assertFailsWith<CustomTeamUserException.TeamUserNotValidException> {
                service.readTeamUser(team, it.user.id, owner.id)
            }
            validator.isExistTeamUser(team, it.user.id)
        }
    }

    @Test
    fun rollbackKeepsMembershipAndIndexesForBothRemovalPaths() = withTeam { owner, first, second ->
        val team = owner.team.id
        transaction.executeWithoutResult { status ->
            service.deleteTeamUser(first.user.id, team)
            service.deleteTeamUser(owner.user.id, team, second.id)
            entityManager.flush()
            assertEquals(setOf(owner.id), roles(team).keys)
            assertEquals(first.id, redis.getTeamUser(first.id)?.id)
            status.setRollbackOnly()
        }
        listOf(first, second).forEach {
            validator.validTeamUser(team, it.user.id)
            assertEquals(it.id, redis.getTeamUser(it.id)?.id)
            assertEquals(it.id, redis.getTeamUserByTeamIdAndUserId(team, it.user.id))
        }
    }

    @Test
    fun bulkRemovalUsesStoredMembershipsAndPreservesOtherUsers() = withTeam { owner, first, second ->
        redis.delete(redis.generateTeamUserDataKey(first.id.value))
        deleter.deleteBy(first.user.id)
        assertRevoked(first)
        assertEquals(second.id, redis.getTeamUser(second.id)?.id)
        redis.delete(redis.generateTeamUserDataKey(second.id.value))
        deleter.deleteBy(owner.team.id)
        assertRevoked(second)
        assertRevoked(owner)
    }

    @Test
    fun delayedInvalidationKeepsNewMembershipIndex() = withTeam { _, old, _ ->
        val new = TeamUser(TeamUserId(-old.id.value), old.profile, old.team, old.user)
        try {
            redis.cacheTeamUser(new)
            redis.deleteTeamUserCache(old)
            assertEquals(new.id, redis.getTeamUserByTeamIdAndUserId(old.team.id, old.user.id))
        } finally {
            redis.deleteTeamUserCache(new)
        }
    }

    @Test
    fun removalRespectsOperatorAndTargetRoles() = withTeam { owner, first, second ->
        val id = owner.team.id
        assertFailsWith<CustomTeamUserException.TeamUserPermissionDeniedException> {
            service.deleteTeamUser(first.user.id, id, second.id)
        }
        assertFailsWith<CustomTeamUserException.OwnerCannotLeaveException> {
            service.deleteTeamUser(owner.user.id, id)
        }
        service.changeRole(owner.user.id, id, first.id, TeamUserRole.LEADER)
        service.changeRole(owner.user.id, id, second.id, TeamUserRole.LEADER)
        listOf(first, second).forEach {
            assertFailsWith<CustomTeamUserException.TeamUserPermissionDeniedException> {
                service.deleteTeamUser(first.user.id, id, it.id)
            }
        }
        assertFailsWith<CustomTeamUserException.OwnerCannotBeModifiedException> {
            service.deleteTeamUser(first.user.id, id, owner.id)
        }
        service.changeRole(owner.user.id, id, second.id, TeamUserRole.MEMBER)
        service.deleteTeamUser(first.user.id, id, second.id)
        service.deleteTeamUser(owner.user.id, id, first.id)
        assertEquals(setOf(owner.id), roles(id).keys)
    }

    private fun assertRevoked(member: TeamUser) {
        val team = member.team.id
        val user = member.user.id
        assertNull(redis.getTeamUser(member.id))
        assertNull(redis.getTeamUserByTeamIdAndUserId(team, user))
        assertEquals(false, member.id in redis.getTeamUserByTeamId(team).orEmpty())
        assertEquals(false, member.id in redis.getTeamUserByUserId(user).orEmpty())
        assertFailsWith<CustomTeamUserException.TeamUserNotValidException> {
            validator.validTeamUser(team, user)
        }
    }

    private fun roles(team: TeamId): Map<TeamUserId, TeamUserRole> =
        requireNotNull(transaction.execute { repository.findByTeamId(team).associate { it.id to it.profile.role } })

    private fun withTeam(test: (TeamUser, TeamUser, TeamUser) -> Unit) {
        val members = requireNotNull(transaction.execute {
            val team = TeamEntity(0, TeamInfoVO("Ownership QA", "")).also(entityManager::persist)
            listOf(TeamUserRole.OWNER, TeamUserRole.MEMBER, TeamUserRole.MEMBER).map { role ->
                val id = UUID.randomUUID().toString()
                val user = UserEntity(0, UserProfileVO("Ownership QA", "$id@balearn.test", null),
                    UserProviderVO(AuthProvider.KAKAO, id)).also(entityManager::persist)
                TeamUserEntity(0, TeamUserProfileVO("Member", "/Avatar.png", role), team, user)
                    .also(entityManager::persist).toDomain()
            }
        })
        try {
            members.forEach(redis::cacheTeamUser)
            test(members[0], members[1], members[2])
        } finally {
            transaction.executeWithoutResult {
                members.forEach { entityManager.find(TeamUserEntity::class.java, it.id.value)?.let(entityManager::remove) }
                entityManager.flush()
                entityManager.remove(entityManager.find(TeamEntity::class.java, members.first().team.id.value))
                members.forEach { entityManager.remove(entityManager.find(UserEntity::class.java, it.user.id.value)) }
            }
            members.forEach(redis::deleteTeamUserCache)
        }
    }
}
