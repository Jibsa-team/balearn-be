package com.jipsa.balearn.infra.websocket.config

import com.jipsa.balearn.domain.team.TeamId
import com.jipsa.balearn.domain.team_user.TeamUserRepository
import com.jipsa.balearn.domain.user.UserId
import com.jipsa.balearn.infra.jwt.exception.CustomJwtException
import org.springframework.context.event.EventListener
import org.springframework.messaging.Message
import org.springframework.messaging.MessageChannel
import org.springframework.messaging.MessageHandler
import org.springframework.messaging.simp.SimpMessageHeaderAccessor
import org.springframework.messaging.simp.SimpMessageType
import org.springframework.messaging.support.ExecutorChannelInterceptor
import org.springframework.stereotype.Component
import org.springframework.web.socket.messaging.SessionDisconnectEvent
import java.util.concurrent.ConcurrentHashMap

private val chatSubscription = Regex("/sub/api/chat/([0-9]+)")

internal fun chatSubscriptionTeam(destination: String?): TeamId? =
    destination?.let(chatSubscription::matchEntire)?.groupValues?.get(1)?.toLongOrNull()?.let(::TeamId)

@Component
class ChatDeliveryAuthorization(private val memberships: TeamUserRepository) : ExecutorChannelInterceptor {
    private val authenticatedSessions = ConcurrentHashMap<String, UserId>()

    internal fun authenticate(sessionId: String, userId: UserId) {
        val existingUser = authenticatedSessions.putIfAbsent(sessionId, userId)
        if (existingUser != null && existingUser != userId) {
            throw CustomJwtException.JwtNotValidateException
        }
    }

    @EventListener
    fun onDisconnect(event: SessionDisconnectEvent) {
        authenticatedSessions.remove(event.sessionId)
    }

    override fun beforeHandle(message: Message<*>, channel: MessageChannel, handler: MessageHandler): Message<*>? {
        if (SimpMessageHeaderAccessor.getMessageType(message.headers) != SimpMessageType.MESSAGE) return message
        val teamId = chatSubscriptionTeam(SimpMessageHeaderAccessor.getDestination(message.headers)) ?: return message
        val sessionId = SimpMessageHeaderAccessor.getSessionId(message.headers) ?: return null
        val userId = authenticatedSessions[sessionId] ?: return null

        // The shared database reflects membership changes made on either node.
        return message.takeIf { memberships.existsByTeamIdAndUserId(teamId, userId) }
    }
}
