package com.jipsa.balearn.domain.chat

import com.jipsa.balearn.api.chat.ChatApi
import com.jipsa.balearn.api.chat.dto.ChatRequest
import com.jipsa.balearn.domain.notification.NotificationService
import com.jipsa.balearn.domain.team.*
import com.jipsa.balearn.domain.team_user.*
import com.jipsa.balearn.domain.team_user.exception.CustomTeamUserException
import com.jipsa.balearn.domain.user.*
import com.jipsa.balearn.domain.user.exception.CustomUserException
import com.jipsa.balearn.infra.redis.ChatPublisher
import com.jipsa.balearn.database.chat.repository.ChatMembershipStore
import org.mockito.Mockito.*
import org.springframework.messaging.simp.stomp.StompCommand
import org.springframework.messaging.simp.stomp.StompHeaderAccessor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ChatSendTests {
    private val members = mock(ChatMembershipStore::class.java)
    private val publisher = mock(ChatPublisher::class.java)
    private val appender = mock(ChatAppender::class.java)
    private val notifications = mock(NotificationService::class.java)
    private val api = ChatApi(ChatService(
        publisher, members, appender,
        mock(ChatReader::class.java), mock(ChatDeleter::class.java), mock(ChatMaintenance::class.java), notifications
    ))
    private val user = User(UserId(2), UserProfile("Member", "member@example.test"), UserProvider(AuthProvider.KAKAO, "test"))
    private val team = Team(TeamId(7), TeamInfo("Team", "Test team"))

    private fun authenticatedHeaders() = StompHeaderAccessor.create(StompCommand.SEND).also { headers ->
        headers.sessionAttributes = mutableMapOf<String, Any>("user" to user)
    }

    @Test
    fun stompSkipsServiceForEmptyAndWhitespaceMessages() {
        val service = mock(ChatService::class.java)
        val controller = ChatApi(service)
        for (message in listOf("", "   ", " \t\n", "\u3000")) {
            controller.sendChatMessage(ChatRequest(message), team.id.value, authenticatedHeaders())
        }
        verifyNoInteractions(service)
    }

    @Test
    fun stompPreservesMessageWhitespace() {
        val service = mock(ChatService::class.java)
        val message = "  hello  world\t\n"
        ChatApi(service).sendChatMessage(ChatRequest(message), team.id.value, authenticatedHeaders())
        verify(service).sendChat(team.id, message, user)
        verifyNoMoreInteractions(service)
    }

    @Test
    fun stompRequiresAuthenticationBeforeCheckingWhitespace() {
        val headers = StompHeaderAccessor.create(StompCommand.SEND)
        assertFailsWith<CustomUserException.UserNotAuthenticatedException> {
            api.sendChatMessage(ChatRequest(" "), team.id.value, headers)
        }
        verifyNoInteractions(members, publisher, appender, notifications)
    }

    @Test
    fun formerMemberCannotSend() {
        assertFailsWith<CustomTeamUserException.TeamUserNotValidException> {
            api.postChat(team.id.value, ChatRequest("draft"), user)
        }
        verifyNoInteractions(publisher, appender, notifications)
    }

    @Test
    fun confirmationMatchesStoredAndPublishedMessage() {
        val profile = TeamUserProfile("Member", "/Avatar.png", TeamUserRole.MEMBER)
        val member = TeamUser(TeamUserId(2), profile, team, user)
        `when`(members.sender(team.id, user.id)).thenReturn(Sender.from(member))
        val response = requireNotNull(api.postChat(team.id.value, ChatRequest("hello"), user).result)
        val saved = mockingDetails(appender).invocations.single().arguments.single() as Chat
        verify(publisher).publish(saved)
        assertEquals(saved.stableId(), response.id)
        assertEquals(team.id.value, response.teamId)
    }
}
