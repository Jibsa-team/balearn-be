package com.jipsa.balearn.infra.redis.repository

import com.fasterxml.jackson.databind.ObjectMapper
import com.jipsa.balearn.domain.chat.Chat
import com.jipsa.balearn.domain.team.TeamId
import com.jipsa.balearn.domain.team_user.TeamUser
import com.jipsa.balearn.domain.team_user.TeamUserId
import com.jipsa.balearn.domain.user.UserId
import org.springframework.data.domain.Pageable
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ScanOptions
import org.springframework.data.redis.core.ZSetOperations
import org.springframework.data.redis.core.script.DefaultRedisScript
import org.springframework.stereotype.Repository
import java.time.Duration
import java.util.UUID
import org.springframework.dao.CannotAcquireLockException
import com.jipsa.balearn.infra.jwt.exception.CustomJwtException
import java.util.concurrent.TimeUnit

@Repository
class RedisRepository(
    private val redisTemplate: RedisTemplate<String, String>,
    private val objectMapper: ObjectMapper
) {
    private val operationValue = redisTemplate.opsForValue()
    private val operationSet = redisTemplate.opsForSet()
    private val operationZSet = redisTemplate.opsForZSet()
    private val operationList = redisTemplate.opsForList()
    private val appendChat = DefaultRedisScript(
        """
        redis.call('ZADD', KEYS[1], ARGV[1], ARGV[2])
        return redis.call('LPUSH', KEYS[2], ARGV[2])
        """.trimIndent(),
        Long::class.javaObjectType
    )
    private val claimChatBatch = DefaultRedisScript(
        """
        if redis.call('EXISTS', KEYS[2]) == 0 and redis.call('EXISTS', KEYS[1]) == 1 then
            redis.call('RENAME', KEYS[1], KEYS[2])
        end
        return 1
        """.trimIndent(),
        Long::class.javaObjectType
    )

    companion object {
        private const val REFRESH_TOKEN_KEY_PREFIX = "refresh_token:"
        private const val LOGIN_TOKEN_KEY_PREFIX = "login_token:"
        private const val BLACK_LIST_TOKEN_KEY_PREFIX = "black_list_token:"

        private const val TEAM_INVITE_CODE_KEY_PREFIX = "team_invite_code:"

        private const val LEADERBOARD_KEY_PREFIX = "leaderboard:"

        private const val CHAT_KEY_PREFIX = "chat:team:"
        private const val CHAT_BATCH_KEY_PREFIX = "chat:batch:"

        private const val TEAM_USER_KEY_PREFIX = "team_user:"
        private const val DATA_KEY_PREFIX = "data:"
        private const val USER_KEY_PREFIX = "user:"
        private const val TEAM_KEY_PREFIX = "team:"
    }

    private val unlock = DefaultRedisScript(
        """
        if redis.call('GET', KEYS[1]) == ARGV[1] then
            return redis.call('DEL', KEYS[1])
        end
        return 0
        """.trimIndent(), Long::class.javaObjectType
    )

    private val rotate = DefaultRedisScript(
        """
        if redis.call('GET', KEYS[1]) ~= ARGV[1] then return -1 end
        if redis.call('GET', KEYS[2]) ~= ARGV[2] then return 0 end
        redis.call('SET', KEYS[3], ARGV[3], 'PX', ARGV[4])
        if ARGV[5] == '' then
            redis.call('DEL', KEYS[2], KEYS[4])
        else
            redis.call('SET', KEYS[4], ARGV[5], 'PX', ARGV[6])
        end
        return 1
        """.trimIndent(), Long::class.javaObjectType
    )

    private fun lockKey(id: UserId) = "lock:reissue:${id.value}"
    fun graceKey(id: UserId) = "reissue:grace:${id.value}"

    fun <T> withReissueLock(id: UserId, action: (String) -> T): T {
        val key = lockKey(id)
        val owner = UUID.randomUUID().toString()
        val start = System.nanoTime()
        while (System.nanoTime() - start < TimeUnit.SECONDS.toNanos(2)) {
            if (operationValue.setIfAbsent(key, owner, 5000, TimeUnit.MILLISECONDS) == true) {
                try {
                    return action(owner)
                } finally {
                    redisTemplate.execute(unlock, listOf(key), owner)
                }
            }
            try {
                Thread.sleep(20)
            } catch (ex: InterruptedException) {
                Thread.currentThread().interrupt()
                throw CannotAcquireLockException("Reissue interrupted", ex)
            }
        }
        throw CannotAcquireLockException("Reissue lock timeout")
    }

    class Grace(
        val previousTokenHash: String,
        val accessToken: String,
        val refreshToken: String,
        val accessExpiresAt: Long
    )

    fun readGrace(id: UserId): Grace? =
        getValue(graceKey(id))?.let { objectMapper.readValue(it, Grace::class.java) }

    // Check both lease ownership and the source token at commit, including after concurrent logout.
    fun rotateToken(id: UserId, owner: String, source: String, refresh: String, validity: Long, grace: Grace?) {
        val refreshKey = generateRefreshTokenKey(id)
        val sourceKey = if (grace == null) generateLoginTokenKey(id) else refreshKey
        val json = grace?.let { objectMapper.writeValueAsString(it) }.orEmpty()
        val ttl = grace?.let { minOf(10_000L, it.accessExpiresAt - System.currentTimeMillis()) } ?: 0L
        if (grace != null && ttl <= 0) throw CustomJwtException.JwtExpriedException
        val result = redisTemplate.execute(
            rotate, listOf(lockKey(id), sourceKey, refreshKey, graceKey(id)),
            owner, source, refresh, validity.toString(), json, ttl.toString()
        )
        when (result) {
            1L -> return
            0L -> throw CustomJwtException.JwtNotValidateException
            else -> throw CannotAcquireLockException("Reissue lease lost")
        }
    }

    fun deleteSession(id: UserId) {
        redisTemplate.delete(listOf(generateRefreshTokenKey(id), generateLoginTokenKey(id), graceKey(id)))
    }

    fun saveValue(key: String, value: String, expirationTime: Long) {
        operationValue.set(key, value, expirationTime, TimeUnit.MILLISECONDS)
    }

    fun getValue(key: String): String? {
        return operationValue[key]
    }

    fun isExistValue(key: String): Boolean {
        return operationValue[key] != null
    }

    fun delete(key: String) {
        redisTemplate.delete(key)
    }

    fun saveSet(key: String, value: String) {
        operationSet.add(key, value)
    }

    fun saveSet(key: String, value: String, expirationTime: Long) {
        operationSet.add(key, value)
        redisTemplate.expire(key, expirationTime, TimeUnit.MILLISECONDS)
    }

    fun isExistSet(key: String, value: String): Boolean {
        return operationSet.isMember(key, value)!!
    }

    fun deleteSet(key: String, value: String) {
        operationSet.remove(key, value)
    }

    fun addZSetScore(key: String, value: String, score: Double) {
        operationZSet.incrementScore(key, value, score)
    }

    fun deleteZSet(key: String, value: String) {
        operationZSet.remove(key, value)
    }

    fun minusZSetScore(key: String, value: String, score: Double) {
        operationZSet.incrementScore(key, value, -score)
    }

    fun getZSetScore(key: String, value: String): Double? {
        return operationZSet.score(key, value)
    }

    fun getZSetRank(key: String, value: String): Long? {
        return operationZSet.reverseRank(key, value)
    }

    fun getTopZSet(key: String, topN: Int = 5): Set<ZSetOperations.TypedTuple<String>>? {
        return operationZSet.reverseRangeWithScores(key, 0, (topN - 1).toLong())
    }

    fun addChatZSetScores(key: String, valuesWithScores: Map<Chat, Double>) {
        val tupleSet = valuesWithScores.map { (value, score) ->
            ZSetOperations.TypedTuple.of(objectMapper.writeValueAsString(value), score)
        }.toSet()

        operationZSet.add(key, tupleSet)
    }

    fun hasChatBefore(key: String, millisecond: Double): Boolean =
        (operationZSet.count(key, Double.NEGATIVE_INFINITY, millisecond - 1) ?: 0L) > 0

    fun getChatZSetValue(key: String, startScore: Double, endScore: Double, pageable: Pageable): Set<Chat> {
        operationZSet.reverseRangeByScore(
            key,
            startScore,
            endScore,
            0,
            pageable.pageSize.toLong()
        )?.let { chatSet ->
            return chatSet.map { objectMapper.readValue(it, Chat::class.java) }.toSet()
        } ?: return emptySet()
    }

    fun getChatZSetValue(key: String, startScore: Double, endScore: Double): Set<Chat>? {
        operationZSet.reverseRangeByScore(
            key,
            startScore,
            endScore
        )?.let { chatSet ->
            return chatSet.map { objectMapper.readValue(it, Chat::class.java) }.toSet()
        } ?: return emptySet()
    }

    fun enqueueChat(chat: Chat, score: Double) {
        val jsonChat = objectMapper.writeValueAsString(chat)
        redisTemplate.execute(appendChat, listOf(generateChatKey(chat.teamId.value), generateChatBatchKey()),
            score.toString(), jsonChat)
    }

    fun getChatList(key: String, start: Long = 0, end: Long = -1): List<Chat> {
        return operationList.range(key, start, end)?.map { objectMapper.readValue(it, Chat::class.java) } ?: emptyList()
    }

    fun getZSetSize(key: String): Long {
        return operationZSet.size(key) ?: 0
    }

    fun readPendingChatBatch(limit: Long): List<Chat> {
        val incoming = generateChatBatchKey()
        val processing = "$incoming:processing"
        redisTemplate.execute(claimChatBatch, listOf(incoming, processing))
        return getChatList(processing, end = limit - 1)
    }

    fun acknowledgeChatBatch(count: Long) {
        operationList.trim("${generateChatBatchKey()}:processing", count, -1)
    }

    fun removeRangeZSet(key: String, start: Long, end: Long) {
        operationZSet.removeRange(key, start, end)
    }

    // A delayed invalidation must not delete a new membership after rejoining.
    private val invalidateMembership = DefaultRedisScript(
        """
        redis.call('DEL', KEYS[1])
        redis.call('SREM', KEYS[2], ARGV[1])
        redis.call('SREM', KEYS[3], ARGV[1])
        if redis.call('GET', KEYS[4]) == ARGV[1] then
            redis.call('DEL', KEYS[4])
        end
        return 1
        """.trimIndent(),
        Long::class.javaObjectType
    )

    fun cacheTeamUser(teamUser: TeamUser) {
        val teamUserJson = objectMapper.writeValueAsString(teamUser)
        operationValue.set(generateTeamUserDataKey(teamUser.id.value), teamUserJson, Duration.ofDays(1))
        operationSet.add(generateTeamUserIdByUserIdKey(teamUser.user.id.value), teamUser.id.value.toString())
        operationSet.add(generateTeamUserIdByTeamIdKey(teamUser.team.id.value), teamUser.id.value.toString())
        operationValue.set(
            generateTeamUserIdByTeamIdAndUserIdKey(teamUser.team.id.value, teamUser.user.id.value),
            teamUser.id.value.toString(),
            Duration.ofDays(1)
        )
    }

    fun getTeamUser(teamUserId: TeamUserId): TeamUser? {
        return operationValue[generateTeamUserDataKey(teamUserId.value)]?.let {
            objectMapper.readValue(it, TeamUser::class.java)
        }
    }

    fun getTeamUserByUserId(userId: UserId): Set<TeamUserId>? {
        return operationSet.members(generateTeamUserIdByUserIdKey(userId.value))?.map { TeamUserId(it.toLong()) }
            ?.toSet()?.takeIf { it.isNotEmpty() }
    }

    fun getTeamUserByTeamId(teamId: TeamId): Set<TeamUserId>? {
        return operationSet.members(generateTeamUserIdByTeamIdKey(teamId.value))?.map { TeamUserId(it.toLong()) }
            ?.toSet()?.takeIf { it.isNotEmpty() }
    }

    fun getTeamUserByTeamIdAndUserId(teamId: TeamId, userId: UserId): TeamUserId? {
        return operationValue[generateTeamUserIdByTeamIdAndUserIdKey(
            teamId.value,
            userId.value
        )]?.let { TeamUserId(it.toLong()) }
    }

    fun deleteTeamUserCache(teamUserId: TeamUserId) {
        getTeamUser(teamUserId)?.let(::deleteTeamUserCache)
    }

    fun deleteTeamUserCache(teamUser: TeamUser) {
        val id = teamUser.id.value
        val userId = teamUser.user.id.value
        val teamId = teamUser.team.id.value
        redisTemplate.execute(
            invalidateMembership,
            listOf(
                generateTeamUserDataKey(id),
                generateTeamUserIdByUserIdKey(userId),
                generateTeamUserIdByTeamIdKey(teamId),
                generateTeamUserIdByTeamIdAndUserIdKey(teamId, userId)
            ),
            id.toString()
        )
    }

    fun updateTeamUserCache(teamUser: TeamUser) {
        deleteTeamUserCache(teamUser.id)
        cacheTeamUser(teamUser)
    }

    fun scanForKeys(pattern: String): List<String> {
        return redisTemplate.execute { connection ->
            val keys = mutableListOf<String>()
            val options = ScanOptions.scanOptions()
                .match(pattern)
                .count(1000) // 한 번에 최대 1000개 조회
                .build()

            connection.keyCommands().scan(options).use { cursor ->
                while (cursor.hasNext()) {
                    keys.add(String(cursor.next()))
                }
            }

            keys
        } ?: emptyList()
    }

    fun generateRefreshTokenKey(userId: UserId): String = "$REFRESH_TOKEN_KEY_PREFIX${userId.value}"
    fun generateLoginTokenKey(userId: UserId): String = "$LOGIN_TOKEN_KEY_PREFIX${userId.value}"
    fun generateBlackListTokenKey(accessToken: String): String = "$BLACK_LIST_TOKEN_KEY_PREFIX${accessToken}"
    fun generateTeamInviteCodeKey(inviteCode: String): String = "$TEAM_INVITE_CODE_KEY_PREFIX${inviteCode}"
    fun generateLeaderboardKey(teamId: Long): String = "$LEADERBOARD_KEY_PREFIX${teamId}"
    fun generateChatKey(teamId: Long): String = "$CHAT_KEY_PREFIX$teamId"
    fun generateChatBatchKey(): String = CHAT_BATCH_KEY_PREFIX
    fun generateChatKeyPattern(): String = "$CHAT_KEY_PREFIX*"
    fun generateTeamUserDataKey(teamUserId: Long): String = "$TEAM_USER_KEY_PREFIX$DATA_KEY_PREFIX$teamUserId"
    fun generateTeamUserIdByUserIdKey(userId: Long): String = "$TEAM_USER_KEY_PREFIX$USER_KEY_PREFIX$userId"
    fun generateTeamUserIdByTeamIdKey(teamId: Long): String = "$TEAM_USER_KEY_PREFIX$TEAM_KEY_PREFIX$teamId"
    fun generateTeamUserIdByTeamIdAndUserIdKey(teamId: Long, userId: Long): String =
        "$TEAM_USER_KEY_PREFIX$TEAM_KEY_PREFIX$teamId:$USER_KEY_PREFIX$userId"
}
