package com.jipsa.balearn.domain.notification

import com.jipsa.balearn.database.mission.entity.MissionEntity
import com.jipsa.balearn.database.mission.entity.MissionInfoVO
import com.jipsa.balearn.database.mission_clear.entity.MissionClearEntity
import com.jipsa.balearn.database.mission_clear.entity.MissionClearEntityId
import com.jipsa.balearn.database.notification.NotificationStore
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
import com.jipsa.balearn.domain.team_user.TeamUserId
import com.jipsa.balearn.domain.team_user.TeamUserRole
import com.jipsa.balearn.domain.user.AuthProvider
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDateTime
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@SpringBootTest
@Transactional
class NotificationIntegrationTests @Autowired constructor(
    private val entityManager: EntityManager,
    private val store: NotificationStore
) {
    @Test
    fun `team events reach members once and follow their membership`() {
        val team = team()
        val owner = member(team, TeamUserRole.OWNER)
        val receiver = member(team)
        val outsider = user()
        entityManager.flush()

        repeat(2) { store.appendTeamEvent(team.id, owner.user.id, NotificationKind.NOTICE, "notice:1", 1, "Test notice") }
        assertEquals(0L, store.unreadCount(owner.user.id))
        assertTrue(inbox(outsider.id).isEmpty())
        val item = inbox(receiver.user.id).single()
        assertEquals(NotificationKind.NOTICE, item.kind)
        assertEquals(1L, item.targetId)
        assertEquals(1L, store.unreadCount(receiver.user.id))
        store.savePreferences(receiver.id, NotificationPreferences(10, false, true))
        assertEquals(NotificationPreferences(10, false, true), store.preferences(receiver.id))

        store.markRead(receiver.user.id, item.id)
        assertEquals(0L, store.unreadCount(receiver.user.id))
        assertTrue(inbox(receiver.user.id).single().readAt != null)
        entityManager.remove(receiver)
        entityManager.flush()
        assertTrue(inbox(receiver.user.id).isEmpty())
        assertEquals(NotificationPreferences(), store.preferences(receiver.id))
    }

    @Test
    fun `chat is grouped and acknowledging a prior message keeps a newer message unread`() {
        val team = team()
        val owner = member(team, TeamUserRole.OWNER)
        val receiver = member(team)
        val muted = member(team)
        entityManager.flush()
        store.savePreferences(muted.id, NotificationPreferences(chatEnabled = false))
        val now = LocalDateTime.of(2026, 12, 4, 9, 0)

        store.appendChat(team.id, owner.user.id, "chat-1", now)
        store.appendChat(team.id, owner.user.id, "chat-2", now.plusSeconds(1))
        store.appendChat(team.id, owner.user.id, "chat-1", now)
        store.markChatRead(receiver.user.id, team.id, "chat-1")
        assertEquals(1, inbox(receiver.user.id).size)
        assertEquals(1L, store.unreadCount(receiver.user.id))
        store.markChatRead(receiver.user.id, team.id, "chat-2")
        store.appendChat(team.id, owner.user.id, "chat-2", now.plusSeconds(1))
        assertEquals(0L, store.unreadCount(receiver.user.id))
        assertEquals(0L, store.unreadCount(muted.user.id))
        assertEquals(0L, store.unreadCount(owner.user.id))
    }

    @Test
    fun `scheduled alerts respect lead times, completion state and deduplication`() {
        val team = team()
        val receiver = member(team)
        val finished = member(team)
        val muted = member(team)
        val now = LocalDateTime.of(2026, 12, 4, 9, 0)
        val schedule = ScheduleEntity(0, team, scheduleInfo = ScheduleInfoVO(
            startTime = now.plusMinutes(20), endTime = now.plusHours(1), address = "", topic = "Study"
        )).persist()
        val mission = MissionEntity(0, schedule, missionInfo = MissionInfoVO("Task")).persist()
        MissionClearEntity(MissionClearEntityId(MissionId(mission.id), TeamUserId(finished.id)), mission, finished).persist()
        entityManager.flush()
        store.savePreferences(finished.id, NotificationPreferences(scheduleLeadMinutes = 10))
        store.savePreferences(muted.id, NotificationPreferences(scheduleLeadMinutes = 0, missionEnabled = false))
        val day = now.toLocalDate().atStartOfDay()

        repeat(2) {
            store.appendScheduleReminders(now)
            store.appendMissionReminders(day, day.plusDays(1))
        }
        val alerts = inbox(receiver.user.id)
        assertEquals(2, alerts.size)
        assertEquals(setOf(NotificationKind.SCHEDULE_REMINDER, NotificationKind.DAILY_MISSIONS), alerts.map { it.kind }.toSet())
        assertEquals(0L, store.unreadCount(finished.user.id))
        assertEquals(0L, store.unreadCount(muted.user.id))
        store.removeUnreadScheduleReminder(team.id, schedule.id)
        assertEquals(NotificationKind.DAILY_MISSIONS, inbox(receiver.user.id).single().kind)
        store.markAllRead(receiver.user.id)
        assertEquals(0L, store.unreadCount(receiver.user.id))
    }

    @Test
    fun `batched chat keeps the latest other sender for each recipient and ignores older batches`() {
        val team = team()
        val first = member(team, TeamUserRole.OWNER)
        val last = member(team)
        val third = member(team)
        val muted = member(team)
        entityManager.flush()
        store.savePreferences(muted.id, NotificationPreferences(chatEnabled = false))
        val time = LocalDateTime.of(2026, 12, 16, 1, 2, 3, 123456000)
        val previous = ChatAlert(first.user.id, "a", time)
        val latest = ChatAlert(last.user.id, "b", time)
        store.appendChat(team.id, latest, previous)
        store.appendChat(team.id, previous, null)
        store.markChatRead(last.user.id, team.id, previous.id)
        store.markChatRead(first.user.id, team.id, latest.id)
        store.markChatRead(third.user.id, team.id, latest.id)
        for (recipient in listOf(first, last, third)) {
            assertTrue(inbox(recipient.user.id).single().readAt != null)
        }
        assertTrue(inbox(muted.user.id).isEmpty())
    }

    private fun inbox(userId: Long) = store.list(userId, 0, 20, false)

    private fun team() = TeamEntity(0, TeamInfoVO("Notification QA", "")).persist()

    private fun user(): UserEntity {
        val key = UUID.randomUUID().toString()
        return UserEntity(0, UserProfileVO("Notification QA", "$key@balearn.test", null),
            UserProviderVO(AuthProvider.KAKAO, key)).persist()
    }

    private fun member(team: TeamEntity, role: TeamUserRole = TeamUserRole.MEMBER) =
        TeamUserEntity(0, TeamUserProfileVO("Notification QA", "/Avatar.png", role), team, user()).persist()

    private fun <T : Any> T.persist(): T {
        entityManager.persist(this)
        return this
    }
}
