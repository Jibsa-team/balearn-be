package com.jipsa.balearn.database.mission_clear.repository

import com.jipsa.balearn.database.mission_clear.entity.MissionScoreJob
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface MissionScoreJobRepository : JpaRepository<MissionScoreJob, Long> {
    @Modifying
    @Query(
        value = """
            INSERT INTO mission_score_jobs (team_id, team_user_id, points, next_attempt_at)
            VALUES (:teamId, :memberId, :points, UTC_TIMESTAMP(6))
        """,
        nativeQuery = true
    )
    fun enqueue(@Param("teamId") teamId: Long, @Param("memberId") memberId: Long, @Param("points") points: Int)

    @Query(
        value = """
            SELECT job.* FROM mission_score_jobs job
            WHERE job.next_attempt_at <= UTC_TIMESTAMP(6)
              AND (:memberId IS NULL OR job.team_user_id = :memberId)
              AND NOT EXISTS (
                  SELECT 1 FROM mission_score_jobs earlier
                  WHERE earlier.team_user_id = job.team_user_id AND earlier.id < job.id
              )
            ORDER BY job.next_attempt_at, job.id
            LIMIT 1 FOR UPDATE SKIP LOCKED
        """,
        nativeQuery = true
    )
    fun lockNextReady(@Param("memberId") memberId: Long?): MissionScoreJob?

    @Modifying
    @Query(
        value = """
            UPDATE mission_score_jobs
            SET next_attempt_at = TIMESTAMPADD(SECOND, 10, UTC_TIMESTAMP(6))
            WHERE id = :id
        """,
        nativeQuery = true
    )
    fun postpone(@Param("id") id: Long)
}
