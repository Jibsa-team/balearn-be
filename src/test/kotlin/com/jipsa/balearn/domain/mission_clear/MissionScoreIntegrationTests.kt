package com.jipsa.balearn.domain.mission_clear

import com.jipsa.balearn.database.mission.entity.MissionEntity
import com.jipsa.balearn.database.mission.entity.MissionInfoVO
import com.jipsa.balearn.database.mission_clear.entity.MissionScoreJob
import com.jipsa.balearn.database.mission_clear.repository.MissionScoreJobRepository
import com.jipsa.balearn.database.schedule.entity.ScheduleEntity
import com.jipsa.balearn.database.schedule.entity.ScheduleInfoVO
import com.jipsa.balearn.database.team.entity.TeamEntity
import com.jipsa.balearn.database.team.entity.TeamInfoVO
import com.jipsa.balearn.database.team_user.entity.TeamUserEntity
import com.jipsa.balearn.database.team_user.entity.TeamUserProfileVO
import com.jipsa.balearn.database.user.entity.UserEntity
import com.jipsa.balearn.database.user.entity.UserProfileVO
import com.jipsa.balearn.database.user.entity.UserProviderVO
import com.jipsa.balearn.domain.mission.MissionId
import com.jipsa.balearn.domain.team_user.TeamUser
import com.jipsa.balearn.domain.team_user.TeamUserRole
import com.jipsa.balearn.domain.user.AuthProvider
import com.jipsa.balearn.infra.redis.repository.MissionScoreRedis
import com.jipsa.balearn.infra.redis.repository.RedisRepository
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.support.TransactionTemplate
import java.time.LocalDateTime
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@SpringBootTest(properties = ["balearn.mission.score-retry-interval-ms=3600000"])
class MissionScoreIntegrationTests @Autowired constructor(
    private val entityManager: EntityManager,
    private val transaction: TransactionTemplate,
    private val service: MissionClearService,
    private val clears: MissionClearRepository,
    private val jobs: MissionScoreJobRepository,
    private val worker: MissionScoreWorker,
    private val projector: MissionScoreRedis,
    private val redis: StringRedisTemplate,
    private val keys: RedisRepository,
    private val jdbc: JdbcTemplate
) {
    @Test
    fun completesAndCancelsImmediatelyWhenRedisIsHealthy() = withMission { fixture ->
        service.appendMissionClear(fixture.teamId, fixture.member.user, fixture.mission)
        assertEquals(50, points(fixture))
        service.appendMissionClear(fixture.teamId, fixture.member.user, fixture.mission)
        assertEquals(50, points(fixture))
        service.deleteMissionClear(fixture.teamId, fixture.member.user, fixture.mission)
        assertEquals(0, points(fixture))
        assertFalse(clears.existsById(fixture.mission, fixture.member.id))
        assertTrue(pending(fixture).isEmpty())
    }

    @Test
    fun retriesAfterRedisFailureWithoutReplacingAnExistingScore() = withMission { fixture ->
        redis.opsForValue().set(board(fixture), "simulated-unavailable-sorted-set")
        service.appendMissionClear(fixture.teamId, fixture.member.user, fixture.mission)
        assertTrue(clears.existsById(fixture.mission, fixture.member.id))
        assertEquals(50, pending(fixture).single().points)
        assertFalse(worker.processOne(fixture.member.id.value))

        restoreBoard(fixture, 150.0)
        makeDue(fixture)
        worker.processPending()

        assertEquals(200, points(fixture))
        assertTrue(pending(fixture).isEmpty())
    }

    @Test
    fun rollbackLeavesNeitherACompletionNorAScoreJob() = withMission { fixture ->
        transaction.executeWithoutResult { status ->
            service.appendMissionClear(fixture.teamId, fixture.member.user, fixture.mission)
            entityManager.flush()
            assertEquals(1, pending(fixture).size)
            assertEquals(0, points(fixture))
            status.setRollbackOnly()
        }

        assertFalse(clears.existsById(fixture.mission, fixture.member.id))
        assertTrue(pending(fixture).isEmpty())
        assertEquals(0, points(fixture))
    }

    @Test
    fun retryAfterRedisAppliedTheJobDoesNotDoubleCount() = withMission { fixture ->
        redis.opsForValue().set(board(fixture), "simulated-unavailable-sorted-set")
        service.appendMissionClear(fixture.teamId, fixture.member.user, fixture.mission)
        val job = pending(fixture).single()
        restoreBoard(fixture, 0.0)

        projector.apply(job) // Redis succeeded before the worker could acknowledge the database job.
        makeDue(fixture)
        worker.processPending()
        assertEquals(50, points(fixture))
        assertTrue(pending(fixture).isEmpty())

        service.deleteMissionClear(fixture.teamId, fixture.member.user, fixture.mission)
        projector.apply(job)
        assertEquals(0, points(fixture))
    }

    @Test
    fun aSecondWorkerCannotApplyALaterJobWhileTheFirstIsLocked() = withMission { fixture ->
        redis.opsForValue().set(board(fixture), "simulated-unavailable-sorted-set")
        service.appendMissionClear(fixture.teamId, fixture.member.user, fixture.mission)
        service.deleteMissionClear(fixture.teamId, fixture.member.user, fixture.mission)
        val ordered = pending(fixture)
        assertEquals(listOf(50, -50), ordered.map { it.points })

        restoreBoard(fixture, 0.0)
        makeDue(fixture)
        val locked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        try {
            val first = executor.submit {
                transaction.executeWithoutResult {
                    assertEquals(ordered.first().id, jobs.lockNextReady(fixture.member.id.value)?.id)
                    locked.countDown()
                    check(release.await(10, SECONDS))
                }
            }
            assertTrue(locked.await(5, SECONDS))
            assertFalse(worker.processOne(fixture.member.id.value))
            assertEquals(0, points(fixture))
            release.countDown()
            first.get(5, SECONDS)
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
        worker.processPending()
        assertTrue(pending(fixture).isEmpty())
        assertEquals(0, points(fixture))
        assertFalse(clears.existsById(fixture.mission, fixture.member.id))
    }

    private fun pending(fixture: Fixture): List<MissionScoreJob> = jdbc.query(
        "SELECT id, team_id, team_user_id, points, next_attempt_at FROM mission_score_jobs WHERE team_user_id = ? ORDER BY id",
        { row, _ ->
            MissionScoreJob(row.getLong("id"), row.getLong("team_id"), row.getLong("team_user_id"),
                row.getInt("points"), row.getObject("next_attempt_at", LocalDateTime::class.java))
        }, fixture.member.id.value
    )

    private fun makeDue(fixture: Fixture) {
        jdbc.update("UPDATE mission_score_jobs SET next_attempt_at = UTC_TIMESTAMP(6) WHERE team_user_id = ?",
            fixture.member.id.value)
    }

    private fun board(fixture: Fixture) = keys.generateLeaderboardKey(fixture.teamId.value)

    private fun points(fixture: Fixture) =
        redis.opsForZSet().score(board(fixture), fixture.member.id.value.toString())?.toInt()

    private fun restoreBoard(fixture: Fixture, points: Double) {
        redis.delete(board(fixture))
        redis.opsForZSet().add(board(fixture), fixture.member.id.value.toString(), points)
    }

    private fun withMission(test: (Fixture) -> Unit) {
        val fixture = requireNotNull(transaction.execute {
            val team = TeamEntity(0, TeamInfoVO("Mission score QA", "")).also(entityManager::persist)
            val key = UUID.randomUUID().toString()
            val user = UserEntity(0, UserProfileVO("Mission score QA", "$key@balearn.test", null),
                UserProviderVO(AuthProvider.KAKAO, key)).also(entityManager::persist)
            val member = TeamUserEntity(0, TeamUserProfileVO("QA", "/Avatar.png", TeamUserRole.OWNER), team, user)
                .also(entityManager::persist)
            val start = LocalDateTime.of(2035, 1, 1, 9, 0)
            val schedule = ScheduleEntity(0, team, scheduleInfo = ScheduleInfoVO(
                startTime = start, endTime = start.plusHours(1), topic = "QA", address = ""
            )).also(entityManager::persist)
            val mission = MissionEntity(0, schedule, missionInfo = MissionInfoVO("QA mission")).also(entityManager::persist)
            Fixture(member.toDomain(), schedule.id, MissionId(mission.id))
        })
        try {
            restoreBoard(fixture, 0.0)
            test(fixture)
        } finally {
            jdbc.update("DELETE FROM mission_score_jobs WHERE team_user_id = ?", fixture.member.id.value)
            val board = board(fixture)
            redis.delete(listOf(board, "{$board}:mission-score-events"))
            transaction.executeWithoutResult {
                entityManager.remove(entityManager.find(ScheduleEntity::class.java, fixture.scheduleId))
                entityManager.flush()
                entityManager.remove(entityManager.find(TeamUserEntity::class.java, fixture.member.id.value))
                entityManager.flush()
                entityManager.remove(entityManager.find(TeamEntity::class.java, fixture.teamId.value))
                entityManager.remove(entityManager.find(UserEntity::class.java, fixture.member.user.id.value))
            }
        }
    }

    private data class Fixture(val member: TeamUser, val scheduleId: Long, val mission: MissionId) {
        val teamId get() = member.team.id
    }
}
