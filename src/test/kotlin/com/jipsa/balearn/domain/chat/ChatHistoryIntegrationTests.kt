package com.jipsa.balearn.domain.chat

import com.jipsa.balearn.database.chat.document.ChatDocument
import com.jipsa.balearn.database.chat.repository.ChatEsRepository
import com.jipsa.balearn.domain.team.TeamId
import com.jipsa.balearn.domain.team_user.TeamUserId
import com.jipsa.balearn.domain.team_user.TeamUserRole
import com.jipsa.balearn.infra.redis.repository.RedisRepository
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.data.elasticsearch.core.ElasticsearchOperations
import java.time.LocalDateTime
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals

@SpringBootTest
class ChatHistoryIntegrationTests @Autowired constructor(
    private val reader: ChatReader,
    private val appender: ChatAppender,
    private val redis: RedisRepository,
    private val archive: ChatRepository,
    private val documents: ChatEsRepository,
    private val operations: ElasticsearchOperations
) {
    @Test
    fun `pages remain complete across cache trimming and archive refresh`() {
        val team = TeamId(UUID.randomUUID().leastSignificantBits)
        val key = redis.generateChatKey(team.value)
        val sender = Sender(TeamUserId(2), "Member", "/Avatar.png", TeamUserRole.MEMBER)
        val time = LocalDateTime.of(2025, 1, 1, 12, 0)
        val chats = (0..62).map { i ->
            val at = when (i) {
                0 -> time.minusSeconds(1)
                62 -> time.plusSeconds(1)
                else -> time.plusNanos((i % 3) * 1000L)
            }
            Chat(ChatId(), team, sender, ChatInfo(i.toString(), ChatType.TALK), at, at)
        }
        val expected = listOf(chats.last()) + chats.subList(1, 62).sortedByDescending { it.stableId() } + chats.first()
        fun verify(size: Int) {
            var last: Chat? = null
            for (chunk in expected.chunked(size) + listOf(emptyList<Chat>())) {
                val page = reader.history(team, last?.createdAt, last?.stableId(), size)
                assertEquals(chunk.map { it.stableId() }, page.map { it.stableId() })
                last = page.lastOrNull()
            }
            assertEquals(listOf("0"), reader.history(team, time, null, 50).map { it.chatInfo.message })
        }
        try {
            appender.appendInRedisBatch(team, chats.shuffled())
            val unusedArchive = mock(ChatRepository::class.java)
            val cached = ChatReader(unusedArchive, redis).history(team, null, null, 50)
            assertEquals(expected.take(50).map { it.stableId() }, cached.map { it.stableId() })
            verifyNoInteractions(unusedArchive)
            verify(50)
            verify(1)
            archive.saveChatsBulk(chats)
            operations.indexOps(ChatDocument::class.java).refresh()
            redis.removeRangeZSet(key, 0, 20)
            verify(50)
            redis.removeRangeZSet(key, 0, -1)
            verify(50)
            verify(1)
        } finally {
            redis.removeRangeZSet(key, 0, -1)
            documents.deleteAllById(chats.map { it.stableId() })
        }
    }
}
