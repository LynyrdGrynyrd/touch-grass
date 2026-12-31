package com.andebugulin.nfcguard.ui

import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.DayTime
import com.andebugulin.nfcguard.ScheduleClock
import com.andebugulin.nfcguard.TimeSlot
import com.andebugulin.nfcguard.testing.schedule
import com.andebugulin.nfcguard.ui.schedules.ScheduleState
import com.andebugulin.nfcguard.ui.schedules.dayGroups
import com.andebugulin.nfcguard.ui.schedules.hasActiveLinks
import com.andebugulin.nfcguard.ui.schedules.nextStart
import com.andebugulin.nfcguard.ui.schedules.scheduleDays
import com.andebugulin.nfcguard.ui.schedules.scheduleStateAt
import java.time.Instant
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Test

class ScheduleSummaryTest {
    @Test fun `weekday groups respect individual overrides and ignore disabled end times`() {
        val s = schedule().copy(timeSlot = TimeSlot(listOf(
            DayTime(4, 9, 0, 18, 0), DayTime(1, 9, 0, 17, 0),
            DayTime(3, 9, 0, 17, 0), DayTime(2, 8, 0, 17, 0)
        )))
        assertEquals(listOf(listOf(1, 3), listOf(2), listOf(4)), s.dayGroups().values.toList())
        assertEquals(listOf(listOf(1, 3, 4), listOf(2)), s.copy(hasEndTime = false).dayGroups().values.toList())
    }

    @Test fun `default length crosses midnight and deselected days are omitted from save`() {
        val days = scheduleDays(setOf(4, 1), mapOf(4 to 22 * 60, 7 to 720), emptyMap())
        assertEquals(listOf(DayTime(1, 9, 0, 17, 0), DayTime(4, 22, 0, 6, 0)), days)
    }

    @Test fun `next start wraps to Monday at a Sunday boundary`() {
        val now = Instant.parse("2026-01-04T22:00:00Z").toEpochMilli()
        val s = schedule().copy(timeSlot = TimeSlot(listOf(DayTime(7, 22, 0, 7, 0), DayTime(1, 9, 0, 17, 0))))
        assertEquals(now + 11 * 3_600_000L, s.nextStart(now, TimeZone.getTimeZone("UTC")))
    }

    @Test fun `manual focus keeps schedule edits protected without claiming the schedule ran`() {
        val s = schedule(modeIds = listOf("work"))
        val state = AppState(activeModes = setOf("work"), manuallyActivatedModes = setOf("work"))
        val during = ScheduleClock.Moment(1, 9 * 60 + 30)
        assertEquals(ScheduleState.NONE, scheduleStateAt(s, state, during))
        assertEquals(true, s.hasActiveLinks(state))
        assertEquals(false, s.hasActiveLinks(state.copy(activeModes = setOf("other"))))
    }

    @Test fun `a Sunday overnight occurrence is active Monday morning until its exact end`() {
        val s = schedule(day = 7, startHour = 22, endHour = 7)
        val active = AppState(activeSchedules = setOf(s.id))
        val paused = active.copy(deactivatedSchedules = setOf(s.id))
        val morning = ScheduleClock.Moment(1, 419)
        assertEquals(ScheduleState.ACTIVE, scheduleStateAt(s, active, morning))
        assertEquals(ScheduleState.DEACTIVATED, scheduleStateAt(s, paused, morning))
        assertEquals(ScheduleState.NONE, scheduleStateAt(s, active, ScheduleClock.Moment(1, 420)))
    }

    @Test fun `a session the clock moved outside its hours still counts as active`() {
        val s = schedule(day = 7, startHour = 22, endHour = 7)
        val held = AppState(activeSchedules = setOf(s.id), heldScheduleEnds = mapOf(s.id to 1L))
        val noon = ScheduleClock.Moment(3, 720)
        assertEquals(ScheduleState.ACTIVE, scheduleStateAt(s, held, noon))
        assertEquals(ScheduleState.NONE, scheduleStateAt(s, held.copy(activeSchedules = emptySet()), noon))
    }
}
