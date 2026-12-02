package com.jipsa.balearn.database.schedule.repository

import com.jipsa.balearn.database.schedule.entity.ScheduleEntity
import com.jipsa.balearn.database.schedule.entity.ScheduleInfoVO
import com.jipsa.balearn.domain.schedule.Schedule
import com.jipsa.balearn.domain.schedule.ScheduleId
import com.jipsa.balearn.domain.schedule.ScheduleRepository
import com.jipsa.balearn.domain.schedule.exception.CustomScheduleException
import com.jipsa.balearn.domain.team.TeamId
import org.springframework.stereotype.Repository
import java.time.LocalDateTime
import kotlin.jvm.optionals.getOrNull

@Repository
class ScheduleRepositoryAdaptor(
    private val scheduleJpaRepository: ScheduleJpaRepository
) : ScheduleRepository {
    override fun save(schedule: Schedule): Schedule {
        if (schedule.id == ScheduleId()) return scheduleJpaRepository.save(ScheduleEntity.from(schedule)).toDomain()
        val existing = scheduleJpaRepository.findById(schedule.id.value).getOrNull()
            ?: throw CustomScheduleException.ScheduleNotFoundException
        existing.scheduleInfo = ScheduleInfoVO.from(schedule.scheduleInfo)
        return scheduleJpaRepository.save(existing).toDomain()
    }

    override fun findById(scheduleId: ScheduleId): Schedule? {
        return scheduleJpaRepository.findById(scheduleId.value).getOrNull()?.toDomain()
    }

    override fun findOverlapping(
        teamId: TeamId,
        start: LocalDateTime,
        end: LocalDateTime
    ): List<Schedule> {
        return scheduleJpaRepository.findOverlapping(teamId.value, start, end)
            .map { it.toDomain() }
    }

    override fun existsByTimeConflict(
        teamId: TeamId,
        start: LocalDateTime,
        end: LocalDateTime,
        excludedId: ScheduleId
    ): Boolean {
        return scheduleJpaRepository.existsByTimeConflict(
            teamId.value,
            start,
            end,
            excludedId.value
        )
    }

    override fun delete(schedule: Schedule) {
        scheduleJpaRepository.delete(ScheduleEntity.from(schedule))
    }

    override fun deleteById(scheduleId: ScheduleId) {
        scheduleJpaRepository.deleteById(scheduleId.value)
    }

    override fun deleteByTeamId(teamId: TeamId) {
        scheduleJpaRepository.deleteByTeam_Id(teamId.value)
    }
}
