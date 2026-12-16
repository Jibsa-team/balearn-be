package com.jipsa.balearn.domain.chat

import com.jipsa.balearn.common.util.toEpochMillis
import com.jipsa.balearn.domain.team.TeamId
import com.jipsa.balearn.infra.redis.repository.RedisRepository
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Pageable
import org.springframework.data.domain.Sort
import org.springframework.stereotype.Component
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

@Component
class ChatReader(
    private val chatRepository: ChatRepository,
    private val redisRepository: RedisRepository
) {
    private val newestFirst = compareByDescending<Chat> { it.createdAt!!.truncatedTo(ChronoUnit.MILLIS) }
        .thenByDescending { it.stableId() }

    fun history(teamId: TeamId, cursor: LocalDateTime?, cursorId: String?, size: Int): List<Chat> {
        val page = PageRequest.of(0, size, Sort.by(Sort.Direction.DESC, "createdAt", "id"))
        val key = redisRepository.generateChatKey(teamId.value)
        val end = cursor?.toEpochMillis()
        val recent = mutableListOf<Chat>()
        // Redis breaks score ties by serialized JSON, not by the stable message ID.
        if (end != null && cursorId != null) {
            recent += redisRepository.getChatZSetValue(key, end, end).orEmpty()
                .filter { it.stableId() < cursorId }
        }
        if (recent.size <= size) {
            val older = redisRepository.getChatZSetValue(
                key, Double.NEGATIVE_INFINITY, end?.minus(1) ?: Double.POSITIVE_INFINITY,
                PageRequest.of(0, size + 1)
            ).toList()
            recent += older
            if (older.size > size) {
                val boundary = older[size].createdAt!!.toEpochMillis()
                if (older[size - 1].createdAt!!.toEpochMillis() == boundary) {
                    recent += redisRepository.getChatZSetValue(key, boundary, boundary).orEmpty()
                }
            }
        }
        val cached = recent.distinctBy { it.stableId() }.sortedWith(newestFirst)
        // Trimming Redis by rank can split a millisecond across the cache and archive.
        if (cached.size > size) {
            val boundary = cached[size - 1].createdAt!!.toEpochMillis()
            // A tie in the limited read is not necessarily the oldest score in Redis.
            if (boundary > cached.last().createdAt!!.toEpochMillis() ||
                redisRepository.hasChatBefore(key, boundary)
            ) return cached.take(size)
        }

        val archived = chatRepository.findByTeamIdAndCursor(teamId, cursor, cursorId, page)
        return (cached + archived).distinctBy { it.stableId() }.sortedWith(newestFirst).take(size)
    }

    fun readInRedisBatch(): List<Chat> {
        return redisRepository.readPendingChatBatch(250)
    }

    fun readInElasticsearch(
        teamId: TeamId,
        start: LocalDateTime = LocalDateTime.now().minusDays(3).truncatedTo(ChronoUnit.MICROS),
        end: LocalDateTime = LocalDateTime.now().truncatedTo(ChronoUnit.MICROS),
        pageable: Pageable
    ): List<Chat> {
        return chatRepository.findByTeamIdBetween(teamId, start, end, pageable)
    }
}
