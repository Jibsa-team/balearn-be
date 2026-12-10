package com.jipsa.balearn.database.mission_clear.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import java.time.LocalDateTime

@Entity
@Table(
    name = "mission_score_jobs",
    indexes = [
        Index(name = "ix_mission_score_ready", columnList = "next_attempt_at,id"),
        Index(name = "ix_mission_score_member", columnList = "team_user_id,id")
    ]
)
class MissionScoreJob(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long,

    @Column(name = "team_id", nullable = false)
    val teamId: Long,

    @Column(name = "team_user_id", nullable = false)
    val teamUserId: Long,

    @Column(nullable = false)
    val points: Int,

    @Column(name = "next_attempt_at", nullable = false)
    val nextAttemptAt: LocalDateTime
)
