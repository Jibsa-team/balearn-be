package com.jipsa.balearn.domain.chat

import com.jipsa.balearn.api.chat.ChatApi
import com.jipsa.balearn.api.chat.dto.ChatRequest
import com.jipsa.balearn.domain.notification.NotificationService
import com.jipsa.balearn.domain.team.*
import com.jipsa.balearn.domain.team_user.*
import com.jipsa.balearn.domain.team_user.exception.CustomTeamUserException
import com.jipsa.balearn.domain.user.*
import com.jipsa.balearn.infra.redis.ChatPublisher
import com.jipsa.balearn.infra.redis.repository.RedisRepository
import org.mockito.Mockito.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ChatSendTests {
    private val members = mock(TeamUserRepository::class.java)
    private val cache = mock(RedisRepository::class.java)
    private val publisher = mock(ChatPublisher::class.java)
    private val appender = mock(ChatAppender::class.java)
    private val notifications = mock(NotificationService::class.java)
    private val api = ChatApi(ChatService(
        publisher, TeamUserReader(members, cache), TeamUserValidator(members, cache), appender,
        mock(ChatReader::class.java), mock(ChatDeleter::class.java), mock(ChatMaintenance::class.java), notifications
    ))
    private val user = User(UserId(2), UserProfile("Member", "member@example.test"), UserProvider(AuthProvider.KAKAO, "test"))
    private val team = Team(TeamId(7), TeamInfo("Team", "Test team"))

    @Test
    fun formerMemberCannotSendEvenWithCachedMembership() {
        `when`(cache.getTeamUserByTeamIdAndUserId(team.id, user.id)).thenReturn(TeamUserId(2))
        assertFailsWith<CustomTeamUserException.TeamUserNotValidException> {
            api.postChat(team.id.value, ChatRequest("draft"), user)
        }
        verifyNoInteractions(publisher, appender, notifications)
    }

    @Test
    fun confirmationMatchesStoredAndPublishedMessage() {
        val profile = TeamUserProfile("Member", "/Avatar.png", TeamUserRole.MEMBER)
        val member = TeamUser(TeamUserId(2), profile, team, user)
        `when`(members.findByTeamIdAndUserId(team.id, user.id)).thenReturn(member)
        val response = requireNotNull(api.postChat(team.id.value, ChatRequest("hello"), user).result)
        val saved = mockingDetails(appender).invocations.single().arguments.single() as Chat
        verify(publisher).publish(saved)
        assertEquals(saved.stableId(), response.id)
        assertEquals(team.id.value, response.teamId)
    }
}
