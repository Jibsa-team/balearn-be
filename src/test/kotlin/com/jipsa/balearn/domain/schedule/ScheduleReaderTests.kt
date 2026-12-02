package com.jipsa.balearn.domain.schedule

import com.jipsa.balearn.domain.schedule.exception.CustomScheduleException
import com.jipsa.balearn.domain.team.TeamId
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import java.time.LocalDateTime
import kotlin.test.assertFailsWith

class ScheduleReaderTests {
    private val repository = mock(ScheduleRepository::class.java)
    private val reader = ScheduleReader(repository)
    private val teamId = TeamId(1)

    @Test
    fun `week 53 spans the calendar year boundary`() {
        reader.readWeeklyScheduleBy(teamId, 2026, 53)

        verify(repository).findOverlapping(teamId, time("2026-12-28T00:00"), time("2027-01-04T00:00"))
    }

    @Test
    fun `week one starts on the Monday of the first ISO week`() {
        reader.readWeeklyScheduleBy(teamId, 2027, 1)

        verify(repository).findOverlapping(teamId, time("2027-01-04T00:00"), time("2027-01-11T00:00"))
    }

    @Test
    fun `only overlapping periods are queried using the exclusive next month boundary`() {
        reader.readMonthlyScheduleBy(teamId, 2027, 1)

        verify(repository).findOverlapping(teamId, time("2027-01-01T00:00"), time("2027-02-01T00:00"))
    }

    @Test
    fun `invalid durations and nonexistent weeks are rejected before querying`() {
        val start = time("2027-01-04T09:30")
        assertFailsWith<CustomScheduleException.ScheduleTimeInvalidException> {
            reader.ensureTimeAvailable(teamId, start, start)
        }
        assertFailsWith<CustomScheduleException.ScheduleTimeInvalidException> {
            reader.ensureTimeAvailable(teamId, start, start.minusMinutes(30))
        }
        assertFailsWith<CustomScheduleException.SchedulePeriodInvalidException> {
            reader.readWeeklyScheduleBy(teamId, 2027, 53)
        }
        verifyNoInteractions(repository)
    }

    @Test
    fun `a time update checks conflicts excluding its own schedule`() {
        val start = time("2027-01-04T09:30")
        val end = time("2027-01-04T10:30")
        val existing = ScheduleId(7)
        reader.ensureTimeAvailable(teamId, start, end, existing)

        verify(repository).existsByTimeConflict(teamId, start, end, existing)
    }

    private fun time(value: String) = LocalDateTime.parse(value)
}
