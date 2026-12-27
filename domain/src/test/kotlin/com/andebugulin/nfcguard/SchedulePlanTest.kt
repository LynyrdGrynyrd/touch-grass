package com.andebugulin.nfcguard

import java.time.Instant
import java.time.LocalDate
import java.util.TimeZone
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class SchedulePlanTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private val monday = LocalDate.of(2026, 10, 5).toEpochDay()
    private val now = at("2026-10-05T12:00")
    private val start = at("2026-10-05T22:00")
    private val bed = Schedule("bed", "Bedtime", TimeSlot(listOf(
        DayTime(1, 22, 0, 7, 0), DayTime(2, 21, 0, 7, 0)
    )), listOf("work"), true)
    private val state = AppState(
        modes = listOf(Mode("work", "Work", listOf("example.news"))), schedules = listOf(bed)
    )

    private fun at(iso: String) = Instant.parse(iso + ":00Z").toEpochMilli()

    @Test fun skipIsDurableAndDoesNotChangeCurrentFocusOrTimers() {
        val active = state.copy(activeModes = setOf("work"), activeSchedules = setOf("bed"),
            timedModeDeactivations = mapOf("work" to now + 1000))
        val skipped = SchedulePlan.changeNextStart(active, bed, start, true, now, utc)!!
        assertEquals(active.copy(skippedScheduleStarts = mapOf("bed" to setOf(monday))), skipped)
        assertEquals(skipped, Json.decodeFromString<AppState>(Json.encodeToString(skipped)))
        assertEquals(emptyMap<String, Set<Long>>(), Json.decodeFromString<AppState>("{}").skippedScheduleStarts)
        assertEquals(active, SchedulePlan.changeNextStart(skipped, bed, start, false, now, utc))
    }

    @Test fun doNotApplyAStaleReviewOrMoveTheSkipToADifferentDate() {
        assertNull(SchedulePlan.changeNextStart(state, bed, start, true, start, utc))
        assertNull(SchedulePlan.changeNextStart(state, bed.copy(name = "Other"), start, true, now, utc))
        assertNull(SchedulePlan.changeNextStart(state, bed, start, true, now, TimeZone.getTimeZone("Asia/Tokyo")))
        val skipped = SchedulePlan.changeNextStart(state, bed, start, true, now, utc)!!
        assertNull(SchedulePlan.changeNextStart(skipped, bed, start, false, start + 1, utc))
        assertNull(SchedulePlan.changeNextStart(skipped, bed, start, true, now, utc))
    }

    @Test fun aSkippedNightSurvivesAlarmDeliveryAndMorningCatchUpEvenAfterAnotherSkip() {
        val skipped = SchedulePlan.changeNextStart(state, bed, start, true, now, utc)!!
        assertEquals(skipped, ScheduleTransitions.applyScheduleActivation(skipped, bed.id,
            start, timeZone = utc).newState)
        val morning = at("2026-10-06T06:45")
        val tuesday = at("2026-10-06T21:00")
        assertEquals(tuesday, SchedulePlan.nextStart(bed, now, utc, setOf(monday)))
        val both = SchedulePlan.changeNextStart(skipped, bed, tuesday, true, morning, utc)!!
        assertEquals(setOf(monday, monday + 1), both.skippedScheduleStarts[bed.id])
        assertEquals(both, ScheduleTransitions.applyScheduleActivation(both, bed.id,
            morning, timeZone = utc).newState)
        assertEquals(emptyList<String>(), ScheduleTransitions.missedScheduleStarts(both, 2, 405, morning, utc))
        assertEquals(listOf("bed"), ScheduleTransitions.missedScheduleStarts(both, 1, 1320,
            at("2026-10-12T22:00"), utc))
        assertEquals(setOf("work"), ScheduleTransitions.applyScheduleActivation(both,
            bed.id, at("2026-10-12T22:00"), timeZone = utc).newState.activeModes)
    }

    @Test fun aSkipFollowsLocalStartDateWhileTravelling() {
        val skipped = SchedulePlan.changeNextStart(state, bed, start, true, now, utc)!!
        val la = TimeZone.getTimeZone("America/Los_Angeles")
        val inLa = at("2026-10-06T05:30")
        assertTrue(ScheduleTransitions.missedScheduleStarts(skipped, 1, 1350, inLa, la).isEmpty())
        assertEquals(skipped, ScheduleTransitions.applyScheduleActivation(skipped, bed.id, inLa, timeZone = la).newState)
        assertEquals(skipped, ScheduleTransitions.applyScheduleActivation(skipped, bed.id,
            at("2026-10-06T14:30"), startDay = monday, timeZone = la).newState)
    }

    @Test fun previewComparesRealWindowsAcrossMidnightAndDoesNotCountTouchingEdges() {
        val early = bed.copy(id = "early", timeSlot = TimeSlot(listOf(DayTime(2, 6, 30, 9, 0))))
        val after = bed.copy(id = "after", timeSlot = TimeSlot(listOf(DayTime(2, 7, 0, 8, 0))))
        val scheduled = state.copy(schedules = listOf(after, bed, early))
        val week = SchedulePlan.week(scheduled, now, utc)
        assertEquals(listOf("bed", "early", "after", "bed"), week.map { it.schedule.id })
        assertEquals(at("2026-10-06T07:00"), week[0].end)
        assertTrue(week[0].overlaps(week[1]))
        assertFalse(week[0].overlaps(week[2]))
        val skipped = SchedulePlan.changeNextStart(scheduled, bed, start, true, now, utc)!!
        val preview = SchedulePlan.week(skipped, now, utc)
        assertTrue(preview[0].skipped)
        assertFalse(preview[0].overlaps(preview[1]))
    }

    @Test fun noInventedEndAndAnOvernightActiveWindowRemainsVisible() {
        val open = bed.copy(id = "open", hasEndTime = false)
        val week = SchedulePlan.week(state.copy(schedules = listOf(open, bed),
            activeSchedules = setOf("bed")), at("2026-10-06T06:00"), utc)
        assertEquals(start, week.first().start)
        assertTrue(week.filter { it.schedule == open }.all { it.end == null })
    }

    @Test fun aSundayClockGapDoesNotShiftTheFollowingMonday() {
        val ny = TimeZone.getTimeZone("America/New_York")
        val trigger = ScheduleClock.nextTrigger(DayTime(1, 2, 30, 8, 0), false,
            at("2026-03-08T06:00"), ny)
        assertEquals(at("2026-03-09T06:30"), trigger)
        assertEquals(at("2026-11-01T06:30"), ScheduleClock.nextTrigger(DayTime(7, 1, 30, 8, 0),
            false, at("2026-10-31T14:00"), ny))
    }

    @Test fun staleAlarmsAfterAnEditUnlockOrLateDeliveryCannotStartFocus() {
        val before = start - 1
        val last = state.copy(scheduleLastStartedAt = mapOf(bed.id to start))
        fun alarm(time: Long, day: Int = 1, current: AppState = state) =
            ScheduleTransitions.applyScheduleActivation(current, bed.id, time, monday, utc, day).newState
        assertEquals(state, alarm(before))
        assertEquals(state, alarm(start, day = 2))
        assertEquals(state, alarm(at("2026-10-06T07:01")))
        assertEquals(last, alarm(start + 1, current = last))
        assertEquals(setOf("work"), alarm(start + 1).activeModes)
        assertEquals(setOf("work"), alarm(at("2026-10-06T06:45")).activeModes)
    }

    @Test fun movingAStartOrMergingANewScheduleCannotInheritAnUnrelatedSkip() {
        val skipped = SchedulePlan.changeNextStart(state, bed, start, true, now, utc)!!
        val renamed = listOf(bed.copy(name = "New name"))
        assertEquals(skipped.skippedScheduleStarts,
            SchedulePlan.withSchedules(skipped, renamed, now, utc).skippedScheduleStarts)
        assertTrue(SchedulePlan.withSchedules(skipped, renamed, now, utc, importing = true)
            .skippedScheduleStarts.isEmpty())
        val moved = bed.copy(timeSlot = TimeSlot(listOf(DayTime(1, 10, 0, 14, 0))))
        val changed = SchedulePlan.withSchedules(skipped, listOf(moved), now, utc)
        assertTrue(changed.skippedScheduleStarts.isEmpty())
        assertTrue(ScheduleTransitions.missedScheduleStarts(changed, 1, 720, now, utc).isEmpty())
        assertEquals(listOf("bed"), ScheduleTransitions.missedScheduleStarts(changed, 1, 720,
            at("2026-10-12T12:00"), utc))
    }

    @Test fun catchUpCannotReplayAnUnlockedNightOrFireBeforeTheSecondRepeatedHour() {
        val zone = TimeZone.getTimeZone("America/New_York")
        val night = bed.copy(timeSlot = TimeSlot(listOf(DayTime(6, 22, 0, 7, 0))))
        val unlocked = state.copy(schedules = listOf(night),
            scheduleLastStartedAt = mapOf(night.id to at("2026-11-01T02:00")),
            deactivatedSchedules = setOf(night.id))
        assertTrue(ScheduleTransitions.missedScheduleStarts(unlocked, 7, 180,
            at("2026-11-01T08:00"), zone).isEmpty())
        val repeated = state.copy(schedules = listOf(
            bed.copy(timeSlot = TimeSlot(listOf(DayTime(7, 1, 30, 8, 0))))))
        assertTrue(ScheduleTransitions.missedScheduleStarts(repeated, 7, 95,
            at("2026-11-01T05:35"), zone).isEmpty())
        assertEquals(listOf(bed.id), ScheduleTransitions.missedScheduleStarts(repeated, 7, 95,
            at("2026-11-01T06:35"), zone))
    }

    @Test fun aSkippedOvernightEndCannotClaimAnotherSchedulesMode() {
        val early = bed.copy(id = "early", timeSlot = TimeSlot(listOf(DayTime(2, 6, 0, 9, 0))))
        val running = state.copy(schedules = listOf(bed, early), activeModes = setOf("work"),
            activeSchedules = setOf("early"), skippedScheduleStarts = mapOf(bed.id to setOf(monday)))
        val morning = ScheduleClock.momentOf(at("2026-10-06T06:15"), utc)
        assertEquals(540, ScheduleClock.modeHeldUntil(running, "work", morning))
        fun end(current: AppState) = ScheduleTransitions.applyScheduleDeactivation(current, bed.id, monday).newState
        assertEquals(running, end(running))
        val ordinary = running.copy(skippedScheduleStarts = emptyMap())
        assertEquals(420, ScheduleClock.modeHeldUntil(ordinary, "work", morning))
        assertTrue(end(ordinary).activeModes.isEmpty())
        val manual = running.copy(manuallyActivatedModes = setOf("work"))
        assertEquals(420, ScheduleClock.modeHeldUntil(manual, "work", morning))
        assertTrue(end(manual).activeModes.isEmpty())
        assertTrue(end(running.copy(activeSchedules = setOf("early", bed.id))).activeModes.isEmpty())
        val paused = running.copy(activeModes = emptySet(), deactivatedSchedules = setOf(bed.id),
            timedModeReactivations = mapOf("work" to at("2026-10-06T07:30")))
        assertTrue(end(paused).timedModeReactivations.isEmpty())
    }

    @Test fun aMissedEndIsRecoveredEvenInsideTheNextSkippedWindow() {
        val desk = bed.copy(timeSlot = TimeSlot(listOf(DayTime(1, 9, 0, 17, 0), DayTime(2, 9, 0, 17, 0))))
        val active = ScheduleTransitions.applyScheduleActivation(state.copy(schedules = listOf(desk)),
            desk.id, at("2026-10-05T09:00"), monday, utc, 1).newState
        val skipped = SchedulePlan.changeNextStart(active, desk, at("2026-10-06T09:00"), true, now, utc)!!

        for (hour in listOf(8, 10)) {
            val restart = at("2026-10-06T00:00") + hour * 3_600_000L
            val ends = ScheduleTransitions.missedScheduleEnds(skipped, 2, hour * 60, restart, utc)
            assertEquals(listOf(desk.id), ends)
            val stopped = ScheduleTransitions.applyScheduleDeactivation(skipped, ends.single()).newState
            assertTrue(stopped.activeModes.isEmpty())
            assertTrue(ScheduleTransitions.missedScheduleStarts(stopped, 2, hour * 60, restart, utc).isEmpty())
        }

        // Without the skip, the previous end and today's start must each apply once.
        val restart = at("2026-10-06T10:00")
        val ends = ScheduleTransitions.missedScheduleEnds(active, 2, 600, restart, utc)
        val stopped = ScheduleTransitions.applyScheduleDeactivation(active, ends.single()).newState
        val starts = ScheduleTransitions.missedScheduleStarts(stopped, 2, 600, restart, utc)
        val resumed = ScheduleTransitions.applyScheduleActivation(stopped, starts.single(), restart, timeZone = utc).newState
        assertEquals(setOf("work"), resumed.activeModes)
        assertTrue(ScheduleTransitions.missedScheduleEnds(resumed, 2, 600, restart, utc).isEmpty())
        assertTrue(ScheduleTransitions.missedScheduleStarts(resumed, 2, 600, restart, utc).isEmpty())
    }

    @Test fun aSkippedOvernightWindowCannotCarryAnEarlierNightPastItsEnd() {
        val active = ScheduleTransitions.applyScheduleActivation(state, bed.id, start, monday, utc, 1).newState
        val skipped = SchedulePlan.changeNextStart(active, bed, at("2026-10-06T21:00"), true, start, utc)!!
        val morning = at("2026-10-07T06:00")
        val ends = ScheduleTransitions.missedScheduleEnds(skipped, 3, 360, morning, utc)
        val stopped = ScheduleTransitions.applyScheduleDeactivation(skipped, ends.single()).newState
        assertTrue(stopped.activeModes.isEmpty())
        assertTrue(ScheduleTransitions.missedScheduleStarts(stopped, 3, 360, morning, utc).isEmpty())
        val manual = ModeActivationLogic.applyManualScheduleActivation(skipped, bed.id, morning - 60_000).newState
        assertTrue(ScheduleTransitions.missedScheduleEnds(manual, 3, 360, morning, utc).isEmpty())
    }

    @Test fun aRemovedWeekdayOrDisabledEndCannotEndANewManualSession() {
        val manual = ModeActivationLogic.applyModeActivation(state, "work", null).newState
        val tuesdayOnly = bed.copy(timeSlot = TimeSlot(bed.timeSlot.dayTimes.drop(1)))
        for (edited in listOf(tuesdayOnly, bed.copy(hasEndTime = false))) {
            val current = manual.copy(schedules = listOf(edited))
            assertEquals(current, ScheduleTransitions.applyScheduleDeactivation(current, bed.id, monday).newState)
        }
        assertTrue(ScheduleTransitions.applyScheduleDeactivation(manual, bed.id, monday).newState.activeModes.isEmpty())
    }
}
