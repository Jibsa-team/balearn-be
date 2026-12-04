package com.jipsa.balearn.domain.notification

import java.time.Instant

enum class NotificationKind {
    NOTICE, SCHEDULE_CHANGED, SCHEDULE_CANCELED, SCHEDULE_REMINDER, DAILY_MISSIONS, CHAT
}

data class InboxNotification(
    val id: Long,
    val teamId: Long,
    val teamName: String,
    val kind: NotificationKind,
    val targetId: Long?,
    val summary: String,
    val occurredAt: Instant,
    val readAt: Instant?
)

data class NotificationPage(
    val items: List<InboxNotification>,
    val hasNext: Boolean
)

data class NotificationPreferences(
    val scheduleLeadMinutes: Int = 30,
    val missionEnabled: Boolean = true,
    val chatEnabled: Boolean = true
)
