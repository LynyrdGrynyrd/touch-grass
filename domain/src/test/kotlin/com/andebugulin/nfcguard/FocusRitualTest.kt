package com.andebugulin.nfcguard

import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusRitualTest {
    private val existing = Mode("active", "Study", listOf("example.music"))
    private val state = AppState(modes = listOf(existing), activeModes = setOf(existing.id))
    private val ritual = FocusRitual(" Bedtime ", " Wind\ndown. ", listOf("example.news", "example.news"))
    private val bedtime = RitualWindow((1..7).toSet(), 22 * 60, 7 * 60)
    private val utc = TimeZone.getTimeZone("UTC")
    private val thursday = 0L

    @Test fun manualModeKeepsOtherModesAndStartsOff() {
        val saved = requireNotNull(ritual.addTo(state, "m", "s", thursday, utc))
        val mode = saved.modes.last()
        assertEquals("Bedtime", mode.name)
        assertEquals("Wind down.", mode.intention)
        assertEquals(listOf("example.news"), mode.blockedApps)
        assertEquals(BlockMode.BLOCK_SELECTED, mode.blockMode)
        assertEquals(listOf("ANY"), mode.effectiveNfcTagIds)
        assertFalse(mode.tapToToggle)
        assertEquals(state.copy(modes = listOf(existing, mode)), saved)
    }

    @Test fun overnightWindowSkipsOnlyTheCurrentOccurrenceEvenAfterAReboot() {
        val morning = thursday + 2 * 60 * 60_000L
        val saved = requireNotNull(ritual.copy(window = bedtime).addTo(state, "m", "s", morning, utc))
        val schedule = saved.schedules.single()
        assertEquals("Bedtime", schedule.name)
        assertEquals(listOf("m"), schedule.linkedModeIds)
        assertTrue(schedule.hasEndTime)
        assertEquals(state.activeModes, saved.activeModes)
        assertTrue(saved.activeSchedules.isEmpty())
        assertTrue(ScheduleClock.isRunning(schedule, 4, 3 * 60))
        assertTrue(ScheduleTransitions.missedScheduleStarts(saved, 4, 3 * 60, morning + 60 * 60_000L, utc).isEmpty())
        assertEquals(listOf("s"), ScheduleTransitions.missedScheduleStarts(saved, 4, 22 * 60, thursday + 22 * 60 * 60_000L, utc))
    }

    @Test fun editedHoursAndDaysAreSavedAndAFutureAlarmCanStartNormally() {
        val draft = ritual.copy(window = RitualWindow(setOf(4, 2), 9 * 60 + 35, 12 * 60 + 5))
        val saved = requireNotNull(draft.addTo(state, "m", "s", thursday, utc))
        assertEquals(listOf(DayTime(2, 9, 35, 12, 5), DayTime(4, 9, 35, 12, 5)),
            saved.schedules.single().timeSlot.dayTimes)
        assertTrue(saved.scheduleLastStartedAt.isEmpty())
        assertEquals(listOf("s"), ScheduleTransitions.missedScheduleStarts(saved, 4, 600, thursday + 600 * 60_000L, utc))
    }

    @Test fun invalidDraftNeverCreatesHalfAPair() {
        for (invalid in listOf(
            ritual.copy(name = "   "), ritual.copy(name = " study "), ritual.copy(name = "a".repeat(31)),
            ritual.copy(apps = emptyList()), ritual.copy(apps = listOf("com.android.dialer")),
            ritual.copy(window = bedtime.copy(days = emptySet())), ritual.copy(window = bedtime.copy(days = setOf(0))),
            ritual.copy(window = bedtime.copy(start = -1)), ritual.copy(window = bedtime.copy(end = 1440)),
            ritual.copy(window = bedtime.copy(end = bedtime.start))
        )) assertNull(invalid.addTo(state, "m", "s", thursday, utc))
    }

    @Test fun changesWhileTheEditorWasOpenCannotOverwriteExistingModesOrSchedules() {
        val draft = ritual.copy(window = bedtime)
        val saved = requireNotNull(draft.addTo(state, "m", "s", thursday, utc))
        assertNull(draft.addTo(saved, "m2", "s2", thursday, utc))
        assertNull(draft.copy(name = "New").addTo(saved, "m", "s2", thursday, utc))
        assertNull(draft.copy(name = "New").addTo(saved, "m2", "s", thursday, utc))
        assertNull(draft.addTo(saved.copy(modes = emptyList()), "m2", "s2", thursday, utc))
    }
}
