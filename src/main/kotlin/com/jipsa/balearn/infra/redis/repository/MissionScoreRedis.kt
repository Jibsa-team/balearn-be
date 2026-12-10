package com.jipsa.balearn.infra.redis.repository

import com.jipsa.balearn.database.mission_clear.entity.MissionScoreJob
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import org.springframework.stereotype.Component

@Component
class MissionScoreRedis(
    private val redis: StringRedisTemplate,
    private val keys: RedisRepository
) {
    fun apply(job: MissionScoreJob) {
        val board = keys.generateLeaderboardKey(job.teamId)
        val receipt = "{$board}:mission-score-events"
        val applied = redis.execute(applyOnce, listOf(board, receipt), job.teamUserId.toString(),
            job.id.toString(), job.points.toString())
        check(applied == 0L || applied == 1L) { "Redis did not acknowledge mission score application" }
    }

    private companion object {
        val applyOnce = DefaultRedisScript(
            """
            local member, id, points = ARGV[1], ARGV[2], ARGV[3]
            local previous = redis.call('HGET', KEYS[2], member)
            if previous and (#previous > #id or (#previous == #id and previous >= id)) then
                return 0
            end
            redis.call('ZINCRBY', KEYS[1], points, member)
            redis.call('HSET', KEYS[2], member, id)
            return 1
            """.trimIndent(),
            Long::class.javaObjectType
        )
    }
}
