package com.jipsa.balearn.domain.schedule

import com.jipsa.balearn.domain.schedule.exception.CustomScheduleException
import com.jipsa.balearn.domain.team.TeamId
import org.springframework.stereotype.Component
import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.time.temporal.WeekFields

@Component
class ScheduleReader(
    private val scheduleRepository: ScheduleRepository
) {
    private val scheduleZone = ZoneId.of("Asia/Seoul")

    fun read(scheduleId: ScheduleId): Schedule =
        scheduleRepository.findById(scheduleId)
            ?: throw CustomScheduleException.ScheduleNotFoundException

    fun readWeeklyScheduleBy(teamId: TeamId): List<Schedule> {
        val monday = LocalDate.now(scheduleZone).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        return readPeriod(teamId, monday, monday.plusWeeks(1))
    }

    fun readWeeklyScheduleBy(teamId: TeamId, year: Int, week: Int): List<Schedule> {
        val monday = try {
            val weeksInYear = LocalDate.of(year, 12, 28).get(WeekFields.ISO.weekOfWeekBasedYear())
            if (week !in 1..weeksInYear) throw CustomScheduleException.SchedulePeriodInvalidException
            LocalDate.of(year, 1, 4)
                .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                .plusWeeks((week - 1).toLong())
        } catch (_: DateTimeException) {
            throw CustomScheduleException.SchedulePeriodInvalidException
        }
        return readPeriod(teamId, monday, monday.plusWeeks(1))
    }

    fun readMonthlyScheduleBy(teamId: TeamId): List<Schedule> {
        val month = YearMonth.now(scheduleZone)
        return readMonthlyScheduleBy(teamId, month.year, month.monthValue)
    }

    fun readMonthlyScheduleBy(teamId: TeamId, year: Int, month: Int): List<Schedule> {
        val start = try {
            LocalDate.of(year, month, 1)
        } catch (_: DateTimeException) {
            throw CustomScheduleException.SchedulePeriodInvalidException
        }
        return readPeriod(teamId, start, start.plusMonths(1))
    }

    fun readDailyScheduleBy(teamId: TeamId): List<Schedule> {
        val today = LocalDate.now(scheduleZone)
        return readPeriod(teamId, today, today.plusDays(1))
    }

    private fun readPeriod(teamId: TeamId, start: LocalDate, end: LocalDate): List<Schedule> =
        scheduleRepository.findOverlapping(teamId, start.atStartOfDay(), end.atStartOfDay())

    fun ensureTimeAvailable(
        teamId: TeamId,
        startTime: LocalDateTime,
        endTime: LocalDateTime,
        excludedId: ScheduleId = ScheduleId()
    ) {
        if (!startTime.isBefore(endTime)) {
            throw CustomScheduleException.ScheduleTimeInvalidException
        }
        if (scheduleRepository.existsByTimeConflict(teamId, startTime, endTime, excludedId)) {
            throw CustomScheduleException.ScheduleTimeOverlapException
        }
    }
}
