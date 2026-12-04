package com.jipsa.balearn.domain.notification

import com.jipsa.balearn.database.notification.NotificationStore
import com.jipsa.balearn.domain.team_user.exception.CustomTeamUserException
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZoneId

@Service
class NotificationService(private val store: NotificationStore) {
    fun inbox(userId: Long, page: Int, unreadOnly: Boolean): NotificationPage {
        require(page in 0..2_000) { "알림 페이지가 유효하지 않습니다." }
        val items = store.list(userId, page * PAGE_SIZE, PAGE_SIZE + 1, unreadOnly)
        return NotificationPage(items.take(PAGE_SIZE), items.size > PAGE_SIZE)
    }

    fun unreadCount(userId: Long): Long = store.unreadCount(userId)

    fun markRead(userId: Long, id: Long) = store.markRead(userId, id)

    fun markAllRead(userId: Long) = store.markAllRead(userId)

    fun markChatRead(userId: Long, teamId: Long, messageId: String) {
        require(messageId.length in 1..100) { "채팅 식별자가 유효하지 않습니다." }
        store.markChatRead(userId, teamId, messageId)
    }

    fun preferences(userId: Long, teamId: Long): NotificationPreferences =
        store.preferences(memberId(userId, teamId))

    @Transactional
    fun savePreferences(userId: Long, teamId: Long, prefs: NotificationPreferences): NotificationPreferences {
        require(prefs.scheduleLeadMinutes in setOf(0, 10, 30, 60)) { "지원하지 않는 일정 알림 시간입니다." }
        store.savePreferences(memberId(userId, teamId), prefs)
        return prefs
    }

    fun teamEvent(teamId: Long, actorId: Long, kind: NotificationKind, key: String, targetId: Long?, summary: String) =
        store.appendTeamEvent(teamId, actorId, kind, key, targetId, summary.take(255))

    fun clearOldScheduleReminder(teamId: Long, scheduleId: Long) =
        store.removeUnreadScheduleReminder(teamId, scheduleId)

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun chatMessage(teamId: Long, actorId: Long, messageId: String, sentAt: Instant) =
        store.appendChat(teamId, actorId, messageId, LocalDateTime.ofInstant(sentAt, ZoneOffset.UTC))

    @Scheduled(fixedDelay = 60_000)
    fun sendScheduleReminders() = store.appendScheduleReminders(LocalDateTime.now(SEOUL))

    @Scheduled(cron = "0 0,15,30,45 19-23 * * *", zone = "Asia/Seoul")
    fun sendDailyMissionReminders() {
        val day = LocalDate.now(SEOUL)
        store.appendMissionReminders(day.atStartOfDay(), day.plusDays(1).atStartOfDay())
    }

    private fun memberId(userId: Long, teamId: Long): Long = store.memberId(userId, teamId)
        ?: throw CustomTeamUserException.TeamUserNotFoundException

    private companion object {
        const val PAGE_SIZE = 20
        val SEOUL: ZoneId = ZoneId.of("Asia/Seoul")
    }
}
