package com.jipsa.balearn.database.notification

import com.jipsa.balearn.domain.notification.ChatAlert
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import com.jipsa.balearn.domain.notification.InboxNotification
import com.jipsa.balearn.domain.notification.NotificationKind
import com.jipsa.balearn.domain.notification.NotificationPreferences
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository
import java.time.LocalDateTime
import java.time.ZoneOffset

@Repository
class NotificationStore(private val jdbc: NamedParameterJdbcTemplate) {
    fun list(userId: Long, offset: Int, limit: Int, unreadOnly: Boolean): List<InboxNotification> = jdbc.query(
        """
        SELECT n.id, m.team_id, t.name AS team_name, n.kind, n.target_id, n.summary, n.occurred_at, n.read_at
        FROM in_app_notifications n
        JOIN team_users m ON m.id = n.team_user_id
        JOIN teams t ON t.id = m.team_id
        WHERE m.user_id = :userId AND m.role <> 'EX_MEMBER' AND (:unreadOnly = false OR n.read_at IS NULL)
        ORDER BY n.occurred_at DESC, n.id DESC
        LIMIT :limit OFFSET :offset
        """.trimIndent(),
        mapOf("userId" to userId, "offset" to offset, "limit" to limit, "unreadOnly" to unreadOnly)
    ) { row, _ ->
        InboxNotification(
            id = row.getLong("id"),
            teamId = row.getLong("team_id"),
            teamName = row.getString("team_name"),
            kind = NotificationKind.valueOf(row.getString("kind")),
            targetId = row.getObject("target_id", java.lang.Long::class.java)?.toLong(),
            summary = row.getString("summary"),
            occurredAt = row.getObject("occurred_at", LocalDateTime::class.java).toInstant(ZoneOffset.UTC),
            readAt = row.getObject("read_at", LocalDateTime::class.java)?.toInstant(ZoneOffset.UTC)
        )
    }

    fun unreadCount(userId: Long): Long = jdbc.queryForObject(
        """
        SELECT count(*) FROM in_app_notifications n
        JOIN team_users m ON m.id = n.team_user_id
        WHERE m.user_id = :userId AND m.role <> 'EX_MEMBER' AND n.read_at IS NULL
        """.trimIndent(),
        mapOf("userId" to userId), Long::class.java
    ) ?: 0L

    fun markRead(userId: Long, notificationId: Long) {
        jdbc.update("$MARK_READ AND n.id = :id", mapOf("userId" to userId, "id" to notificationId))
    }

    fun markAllRead(userId: Long) {
        jdbc.update(MARK_READ, mapOf("userId" to userId))
    }

    fun markChatRead(userId: Long, teamId: Long, messageId: String) {
        jdbc.update(
            "$MARK_READ AND m.team_id = :teamId AND n.kind = 'CHAT' AND n.source_ref = :messageId",
            mapOf("userId" to userId, "teamId" to teamId, "messageId" to messageId)
        )
    }

    fun memberId(userId: Long, teamId: Long): Long? = jdbc.query(
        "SELECT id FROM team_users WHERE user_id = :userId AND team_id = :teamId AND role <> 'EX_MEMBER' LIMIT 1",
        mapOf("userId" to userId, "teamId" to teamId)
    ) { row, _ -> row.getLong("id") }.firstOrNull()

    fun preferences(memberId: Long): NotificationPreferences = jdbc.query(
        "SELECT schedule_lead_minutes, mission_enabled, chat_enabled FROM notification_preferences WHERE team_user_id = :id",
        mapOf("id" to memberId)
    ) { row, _ ->
        NotificationPreferences(row.getInt(1), row.getBoolean(2), row.getBoolean(3))
    }.firstOrNull() ?: NotificationPreferences()

    fun savePreferences(memberId: Long, prefs: NotificationPreferences) {
        jdbc.update(
            """
            INSERT INTO notification_preferences (team_user_id, schedule_lead_minutes, mission_enabled, chat_enabled)
            VALUES (:memberId, :lead, :missions, :chat)
            ON DUPLICATE KEY UPDATE schedule_lead_minutes = :lead, mission_enabled = :missions, chat_enabled = :chat
            """.trimIndent(),
            mapOf("memberId" to memberId, "lead" to prefs.scheduleLeadMinutes, "missions" to prefs.missionEnabled, "chat" to prefs.chatEnabled)
        )
    }

    fun appendTeamEvent(teamId: Long, actorId: Long, kind: NotificationKind, key: String, targetId: Long?, summary: String) {
        jdbc.update(
            """
            $INSERT
            SELECT m.id, :key, :kind, :targetId, NULL, :summary, UTC_TIMESTAMP(6), NULL
            FROM team_users m WHERE m.team_id = :teamId AND m.user_id <> :actorId AND m.role <> 'EX_MEMBER'
            $SKIP_DUPLICATE
            """.trimIndent(),
            mapOf("teamId" to teamId, "actorId" to actorId, "kind" to kind.name,
                "key" to key, "targetId" to targetId, "summary" to summary)
        )
    }

    fun appendChat(teamId: Long, actorId: Long, messageId: String, sentAt: LocalDateTime) =
        appendChat(teamId, ChatAlert(actorId, messageId, sentAt), null)

    @Transactional(isolation = Isolation.READ_COMMITTED)
    internal fun appendChat(teamId: Long, latest: ChatAlert, other: ChatAlert?) {
        jdbc.update(
            """
            $INSERT
            SELECT recipient, 'chat', 'CHAT', NULL, incoming_id, '새 채팅 메시지가 있어요.', incoming_at, NULL
            FROM (
              SELECT m.id AS recipient,
                     IF(m.user_id = :actorId, :otherId, :messageId) AS incoming_id,
                     IF(m.user_id = :actorId, :otherAt, :sentAt) AS incoming_at
              FROM team_users m LEFT JOIN notification_preferences p ON p.team_user_id = m.id
              WHERE m.team_id = :teamId AND (m.user_id <> :actorId OR :hasOther)
                AND m.role <> 'EX_MEMBER' AND COALESCE(p.chat_enabled, true) = true
            ) incoming
            ORDER BY recipient
            ON DUPLICATE KEY UPDATE
              read_at = IF($NEWER_CHAT, NULL, read_at),
              source_ref = IF($NEWER_CHAT, incoming_id, source_ref),
              occurred_at = GREATEST(occurred_at, incoming_at)
            """.trimIndent(),
            mapOf(
                "teamId" to teamId, "actorId" to latest.actor, "messageId" to latest.id, "sentAt" to latest.sentAt,
                "hasOther" to (other != null), "otherId" to (other ?: latest).id, "otherAt" to (other ?: latest).sentAt
            )
        )
    }

    fun removeUnreadScheduleReminder(teamId: Long, scheduleId: Long) {
        jdbc.update(
            """
            DELETE n FROM in_app_notifications n JOIN team_users m ON m.id = n.team_user_id
            WHERE m.team_id = :teamId AND n.kind = 'SCHEDULE_REMINDER' AND n.target_id = :scheduleId AND n.read_at IS NULL
            """.trimIndent(),
            mapOf("teamId" to teamId, "scheduleId" to scheduleId)
        )
    }

    fun appendScheduleReminders(now: LocalDateTime) {
        jdbc.update(
            """
            $INSERT
            SELECT m.id, CONCAT('reminder:', s.id, ':', DATE_FORMAT(s.start_time, '%Y%m%d%H%i%s.%f')),
                   'SCHEDULE_REMINDER', s.id, NULL, LEFT(CONCAT(s.topic, ' · ', DATE_FORMAT(s.start_time, '%m/%d %H:%i')), 255),
                   UTC_TIMESTAMP(6), NULL
            FROM schedules s JOIN team_users m ON m.team_id = s.team_id
            LEFT JOIN notification_preferences p ON p.team_user_id = m.id
            WHERE s.start_time > :now AND s.start_time <= :latest AND m.role <> 'EX_MEMBER'
              AND s.start_time <= TIMESTAMPADD(MINUTE, COALESCE(p.schedule_lead_minutes, 30), :now)
            $SKIP_DUPLICATE
            """.trimIndent(),
            mapOf("now" to now, "latest" to now.plusHours(1))
        )
    }

    fun appendMissionReminders(dayStart: LocalDateTime, dayEnd: LocalDateTime) {
        jdbc.update(
            """
            $INSERT
            SELECT m.id, :key, 'DAILY_MISSIONS', NULL, NULL,
                   CONCAT(:dayLabel, ' 미완료 미션 ', COUNT(*), '개를 확인해 주세요.'), UTC_TIMESTAMP(6), NULL
            FROM schedules s
            JOIN missions task ON task.schedule_id = s.id
            JOIN team_users m ON m.team_id = s.team_id
            LEFT JOIN notification_preferences p ON p.team_user_id = m.id
            LEFT JOIN mission_clears done ON done.mission_id = task.id AND done.team_user_id = m.id
            WHERE s.start_time < :end AND s.end_time > :start AND done.mission_id IS NULL
              AND m.role <> 'EX_MEMBER' AND COALESCE(p.mission_enabled, true) = true
            GROUP BY m.id
            $SKIP_DUPLICATE
            """.trimIndent(),
            mapOf("key" to "mission:${dayStart.toLocalDate()}", "dayLabel" to "${dayStart.monthValue}/${dayStart.dayOfMonth}",
                "start" to dayStart, "end" to dayEnd)
        )
    }

    private companion object {
        const val INSERT = "INSERT INTO in_app_notifications (team_user_id, event_key, kind, target_id, source_ref, summary, occurred_at, read_at)"
        const val SKIP_DUPLICATE = "ON DUPLICATE KEY UPDATE event_key = in_app_notifications.event_key"
        const val NEWER_CHAT = "(incoming_at > occurred_at OR (incoming_at = occurred_at AND incoming_id > source_ref))"
        const val MARK_READ = """
            UPDATE in_app_notifications n JOIN team_users m ON m.id = n.team_user_id
            SET n.read_at = UTC_TIMESTAMP(6)
            WHERE m.user_id = :userId AND m.role <> 'EX_MEMBER' AND n.read_at IS NULL
        """
    }
}
