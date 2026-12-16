package com.jipsa.balearn.domain.team_user

import com.jipsa.balearn.database.team.entity.TeamEntity
import com.jipsa.balearn.database.team.entity.TeamInfoVO
import com.jipsa.balearn.database.team_user.entity.TeamUserEntity
import com.jipsa.balearn.database.team_user.entity.TeamUserProfileVO
import com.jipsa.balearn.database.user.entity.UserEntity
import com.jipsa.balearn.database.user.entity.UserProfileVO
import com.jipsa.balearn.database.user.entity.UserProviderVO
import com.jipsa.balearn.domain.user.AuthProvider
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.transaction.support.TransactionTemplate
import java.util.UUID

import com.jipsa.balearn.infra.jwt.JwtGenerator
import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.io.File

@EnabledIfEnvironmentVariable(named = "CHAT_LOAD_FIXTURE", matches = "isolated")
@SpringBootTest
class ChatLoadFixture @Autowired constructor(
    private val entityManager: EntityManager,
    private val transaction: TransactionTemplate,
    private val tokens: JwtGenerator,
    private val mapper: ObjectMapper
) {
    @Test
    fun prepareIsolatedRooms() {
        val rooms = listOf(10, 50, 100, 300).map { size ->
            transaction.execute {
                entityManager.unwrap(org.hibernate.Session::class.java).doWork {
                    check(it.catalog == "chat_qa")
                }
                val team = TeamEntity(0, TeamInfoVO("Load $size", "")).also(entityManager::persist)
                val members = List(size) { i ->
                    val id = UUID.randomUUID().toString()
                    val user = UserEntity(0, UserProfileVO("Load", "$id@balearn.test", null),
                        UserProviderVO(AuthProvider.KAKAO, id)).also(entityManager::persist)
                    val role = if (i == 0) TeamUserRole.OWNER else TeamUserRole.MEMBER
                    val member = TeamUserEntity(0, TeamUserProfileVO("Load", "/Avatar.png", role), team, user)
                        .also(entityManager::persist).toDomain()
                    tokens.generateAccessToken(member.user)
                }
                mapOf("team" to team.id, "tokens" to members)
            }
        }
        mapper.writeValue(File("/fixture/rooms.json"), rooms)
    }
}
