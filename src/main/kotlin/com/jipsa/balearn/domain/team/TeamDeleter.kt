package com.jipsa.balearn.domain.team

import com.jipsa.balearn.domain.learning_file.LearningFileDeleter
import com.jipsa.balearn.domain.notice.NoticeDeleter
import com.jipsa.balearn.domain.schedule.ScheduleDeleter
import com.jipsa.balearn.domain.team_goal.TeamGoalDeleter
import com.jipsa.balearn.domain.team_user.TeamUserDeleter
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

@Component
class TeamDeleter(
    private val teamRepository: TeamRepository,
    private val teamUserDeleter: TeamUserDeleter,
    private val teamGoalDeleter: TeamGoalDeleter,
    private val noticeDeleter: NoticeDeleter,
    private val scheduleDeleter: ScheduleDeleter,
    private val learningFileDeleter: LearningFileDeleter
) {
    @Transactional
    fun delete(team: Team) = delete(team.id)

    @Transactional
    fun delete(teamId: TeamId) {
        val team = teamRepository.findForDeletion(teamId) ?: return
        teamUserDeleter.deleteBy(teamId)
        teamGoalDeleter.deleteBy(teamId)
        noticeDeleter.deleteBy(teamId)
        scheduleDeleter.deleteBy(teamId)
        learningFileDeleter.deleteBy(teamId)

        teamRepository.delete(team)
    }
}
