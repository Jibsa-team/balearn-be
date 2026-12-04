package com.jipsa.balearn.database.notification

import com.jipsa.balearn.database.team_user.entity.TeamUserEntity
import com.jipsa.balearn.domain.notification.NotificationKind
import jakarta.persistence.*
import org.hibernate.annotations.OnDelete
import org.hibernate.annotations.OnDeleteAction
import java.time.LocalDateTime

@Entity
@Table(
    name = "in_app_notifications",
    uniqueConstraints = [UniqueConstraint(name = "uk_notification_event", columnNames = ["team_user_id", "event_key"])],
    indexes = [Index(name = "ix_notification_inbox", columnList = "team_user_id,read_at,occurred_at")]
)
class NotificationEntity(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long,
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "team_user_id", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    val recipient: TeamUserEntity,
    @Column(name = "event_key", length = 100, nullable = false)
    val eventKey: String,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val kind: NotificationKind,
    @Column(name = "target_id")
    val targetId: Long?,
    @Column(name = "source_ref", length = 100)
    val sourceRef: String?,
    @Column(length = 255, nullable = false)
    val summary: String,
    @Column(name = "occurred_at", nullable = false)
    val occurredAt: LocalDateTime,
    @Column(name = "read_at")
    val readAt: LocalDateTime?
)

@Entity
@Table(name = "notification_preferences")
class NotificationPreferenceEntity(
    @Id
    @Column(name = "team_user_id")
    val teamUserId: Long,
    @MapsId
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "team_user_id")
    @OnDelete(action = OnDeleteAction.CASCADE)
    val recipient: TeamUserEntity,
    @Column(name = "schedule_lead_minutes", nullable = false)
    val scheduleLeadMinutes: Int,
    @Column(name = "mission_enabled", nullable = false)
    val missionEnabled: Boolean,
    @Column(name = "chat_enabled", nullable = false)
    val chatEnabled: Boolean
)
