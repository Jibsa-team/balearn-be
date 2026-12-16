package com.jipsa.balearn.domain.chat

import com.jipsa.balearn.domain.notification.NotificationService
import com.jipsa.balearn.domain.team.TeamId
import com.jipsa.balearn.database.chat.repository.ChatMembershipStore
import com.jipsa.balearn.domain.team_user.exception.CustomTeamUserException
import com.jipsa.balearn.domain.user.User
import com.jipsa.balearn.infra.redis.ChatPublisher
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import java.time.LocalDateTime
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

@Service
class ChatService(
    private val chatPublisher: ChatPublisher,
    private val memberships: ChatMembershipStore,
    private val chatAppender: ChatAppender,
    private val chatReader: ChatReader,
    private val chatDeleter: ChatDeleter,
    private val chatMaintenance: ChatMaintenance,
    private val notifications: NotificationService
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    // Release the membership read connection before Redis and the notification transaction.
    fun sendChat(teamId: TeamId, message: String, user: User): Chat {
        val sender = memberships.sender(teamId, user.id)
            ?: throw CustomTeamUserException.TeamUserNotValidException
        val sentAt = Instant.now().truncatedTo(ChronoUnit.MICROS)
        val now = LocalDateTime.ofInstant(sentAt, ZoneId.systemDefault())
        val chat = Chat(
            teamId = teamId,
            sender = sender,
            chatInfo = ChatInfo(
                message,
                ChatType.TALK
            ),
            createdAt = now,
            modifiedAt = now
        )
        chatAppender.appendInRedis(chat)
        try {
            notifications.chatMessage(teamId.value, user.id.value, chat.stableId(), sentAt)
        } catch (error: RuntimeException) {
            logger.warn("Could not update the chat notification for team {}", teamId.value, error)
        }
        chatPublisher.publish(chat)
        return chat
    }

    fun getChatList(user: User, teamId: TeamId, cursor: LocalDateTime?, size: Int, cursorId: String?): List<Chat> {
        if (!memberships.isMember(teamId, user.id)) throw CustomTeamUserException.TeamUserNotValidException
        return chatReader.history(teamId, cursor, cursorId, size)
    }

    @Scheduled(fixedDelay = 60_000)
    fun appendChatInElasticsearch() {
        chatMaintenance.withLock {
            repeat(20) {
                val batch = chatReader.readInRedisBatch()
                if (batch.isEmpty()) return@withLock
                chatAppender.appendInElasticsearchBatch(batch)
                chatDeleter.acknowledgeChatBatch(batch.size.toLong())
            }
        }
    }

    @Scheduled(fixedDelay = 360_000)
    fun decreaseChatInRedis() {
        chatMaintenance.withLock { chatDeleter.decreaseChatInRedis() }
    }
}
