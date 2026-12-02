package com.jipsa.balearn.domain.schedule

import com.jipsa.balearn.domain.team.TeamId
import java.time.LocalDateTime

interface ScheduleRepository {
    fun save(schedule: Schedule): Schedule
    fun findById(scheduleId: ScheduleId): Schedule?
    fun findOverlapping(teamId: TeamId, start: LocalDateTime, end: LocalDateTime): List<Schedule>
    fun delete(schedule: Schedule)
    fun deleteById(scheduleId: ScheduleId)
    fun existsByTimeConflict(teamId: TeamId, start: LocalDateTime, end: LocalDateTime, excludedId: ScheduleId): Boolean
    fun deleteByTeamId(teamId: TeamId)
}
