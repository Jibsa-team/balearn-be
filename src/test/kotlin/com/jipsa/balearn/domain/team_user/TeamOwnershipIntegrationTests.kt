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
            assertNull(chats.sender(id, member.user.id))
            assertEquals(false, chats.isMember(id, member.user.id))
        } finally {
            transaction.executeWithoutResult {
                entityManager.createNativeQuery("UPDATE team_users SET role = 'MEMBER' WHERE id = ?1")
                    .setParameter(1, member.id.value).executeUpdate()
            }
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
                members.forEach { entityManager.remove(entityManager.find(TeamUserEntity::class.java, it.id.value)) }
                entityManager.flush()
                entityManager.remove(entityManager.find(TeamEntity::class.java, members.first().team.id.value))
                members.forEach { entityManager.remove(entityManager.find(UserEntity::class.java, it.user.id.value)) }
            }
            members.forEach(redis::deleteTeamUserCache)
        }
    }
}
