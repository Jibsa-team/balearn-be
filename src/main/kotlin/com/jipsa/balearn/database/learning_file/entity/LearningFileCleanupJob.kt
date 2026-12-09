package com.jipsa.balearn.database.learning_file.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import java.time.LocalDateTime

@Entity
@Table(
    name = "learning_file_cleanup_jobs",
    indexes = [Index(name = "ix_learning_file_cleanup_ready", columnList = "next_attempt_at,file_id")]
)
class LearningFileCleanupJob(
    @Id @Column(name = "file_id")
    val fileId: Long,

    @Column(name = "file_url", nullable = false)
    val fileUrl: String,

    @Column(name = "next_attempt_at", nullable = false)
    val nextAttemptAt: LocalDateTime
)
