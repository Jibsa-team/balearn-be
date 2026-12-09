package com.jipsa.balearn.database.learning_file.repository

import com.jipsa.balearn.database.learning_file.entity.LearningFileCleanupJob
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface LearningFileCleanupRepository : JpaRepository<LearningFileCleanupJob, Long> {
    @Modifying(flushAutomatically = true)
    @Query(
        value = """
            INSERT INTO learning_file_cleanup_jobs (file_id, file_url, next_attempt_at)
            SELECT id, file_url, UTC_TIMESTAMP(6) FROM learning_files WHERE team_id = :teamId
        """,
        nativeQuery = true
    )
    fun enqueueTeamFiles(@Param("teamId") teamId: Long)

    @Query(
        value = """
            SELECT file_id, file_url, next_attempt_at
            FROM learning_file_cleanup_jobs
            WHERE next_attempt_at <= UTC_TIMESTAMP(6)
            ORDER BY next_attempt_at, file_id
            LIMIT 1 FOR UPDATE SKIP LOCKED
        """,
        nativeQuery = true
    )
    fun lockNextReady(): LearningFileCleanupJob?

    @Modifying
    @Query(
        value = """
            UPDATE learning_file_cleanup_jobs
            SET next_attempt_at = TIMESTAMPADD(MINUTE, 1, UTC_TIMESTAMP(6))
            WHERE file_id = :fileId
        """,
        nativeQuery = true
    )
    fun postpone(@Param("fileId") fileId: Long)
}
