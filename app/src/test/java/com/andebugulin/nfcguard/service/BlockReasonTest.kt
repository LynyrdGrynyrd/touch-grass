package com.andebugulin.nfcguard.service

import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.BlockDecider
import com.andebugulin.nfcguard.BlockMode
import com.andebugulin.nfcguard.DayTime
import com.andebugulin.nfcguard.Mode
import com.andebugulin.nfcguard.NfcTag
import com.andebugulin.nfcguard.Schedule
import com.andebugulin.nfcguard.TimeSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.util.TimeZone

class BlockReasonTest {
    private val app = "example.news"
    private val work = Mode("work", "Deep work", listOf(app))
    private val evening = Mode("night", "Wind down", listOf(app))
    private val bedtime = Schedule("bedtime", "Bedtime", TimeSlot(listOf(DayTime(7, 22, 0, 7, 0))),
        listOf(evening.id), hasEndTime = true)
    private val utc = TimeZone.getTimeZone("UTC")
    private val now = Instant.parse("2026-01-05T01:00:00Z").toEpochMilli() // Monday
    private val state = AppState(
        modes = listOf(work, evening, Mode("music", "Music", listOf("example.other"))),
        activeModes = setOf(work.id, evening.id, "music"),
        manuallyActivatedModes = setOf(work.id),
        schedules = listOf(bedtime), activeSchedules = setOf(bedtime.id)
    )

    @Test fun onlyMatchingModesAppearWithTheirOwnEndConditionsAcrossMidnight() {
        val reason = requireNotNull(blockReason(state, app, now, zone = utc))
        assertEquals(listOf(BlockReason.Cause("Deep work"),
            BlockReason.Cause("Wind down", endsAt = now + 6 * 3_600_000L, scheduled = true)), reason.causes)
        val paused = state.copy(activeModes = state.activeModes - work.id,
            timedModeReactivations = mapOf(work.id to now + 60_000))
        assertEquals("Wind down", blockReason(paused, app, now, zone = utc)?.causes?.single()?.name)
    }

    @Test fun aTimerOutranksTheEarliestOfSeveralActiveScheduleEnds() {
        val morning = bedtime.copy(id = "morning", timeSlot = TimeSlot(listOf(DayTime(1, 0, 45, 2, 0))))
        val overlapping = state.copy(schedules = listOf(bedtime, morning),
            activeSchedules = setOf(bedtime.id, morning.id))
        assertEquals(now + 3_600_000, blockReason(overlapping, app, now, zone = utc)?.causes?.last()?.endsAt)
        val timerEnd = now + 9 * 3_600_000L
        val timed = overlapping.copy(timedModeDeactivations = mapOf(evening.id to timerEnd))
        assertEquals(BlockReason.Cause("Wind down", endsAt = timerEnd),
            blockReason(timed, app, now, zone = utc)?.causes?.last())
    }

    @Test fun aScheduleHeldThroughAClockChangeShowsItsRealEnd() {
        val end = now + 9 * 3_600_000L
        val held = state.copy(heldScheduleEnds = mapOf(bedtime.id to end - 200))
        assertEquals(BlockReason.Cause("Wind down", endsAt = end, scheduled = true),
            blockReason(held, app, now, zone = utc)?.causes?.last())
    }

    @Test fun matchingHoursAloneNeverGiveAnUntimedModeADeadline() {
        val unstarted = state.copy(activeSchedules = emptySet())
        assertNull(blockReason(unstarted, app, now, zone = utc)?.causes?.last()?.endsAt)
        val indefinite = state.copy(schedules = listOf(bedtime.copy(hasEndTime = false)))
        assertNull(blockReason(indefinite, app, now, zone = utc)?.causes?.last()?.endsAt)
    }

    @Test fun allowListUnionOverridesUnrelatedBlocksAndKeepsExemptions() {
        val calls = Mode("calls", "Family", listOf("example.calls"), BlockMode.ALLOW_SELECTED)
        val study = Mode("study", "Study", listOf("example.notes"), BlockMode.ALLOW_SELECTED)
        val mixed = state.copy(modes = state.modes + calls + study,
            activeModes = state.activeModes + calls.id + study.id)
        assertNull(blockReason(mixed, "example.calls"))
        assertNull(blockReason(mixed, "example.notes"))
        assertNull(blockReason(mixed, "com.android.settings"))
        val reason = requireNotNull(blockReason(mixed, app))
        assertEquals(true, reason.allowList)
        assertEquals(listOf("Family", "Study"), reason.causes.map { it.name })
    }

    @Test fun neverShowModeNamesForAStaleCommand() {
        val wrongMode = BlockerService.Enforcement(setOf(work.id), BlockDecider.ruleFor(state))
        val wrongRule = BlockerService.Enforcement(state.activeModes,
            BlockDecider.Rule(BlockMode.BLOCK_SELECTED, setOf(app)))
        assertNull(blockReason(state, app, now, wrongMode))
        assertNull(blockReason(state, app, now, wrongRule))
    }

    @Test fun aPuckIsExplainedByItsSavedNameOnlyWhenPairingIsValid() {
        val mode = work.copy(nfcTagIds = listOf("hidden-id"), tapToToggle = true)
        val paired = AppState(modes = listOf(mode), activeModes = setOf(mode.id),
            nfcTags = listOf(NfcTag("hidden-id", "Desk puck")))
        val reason = requireNotNull(blockReason(paired, app))
        assertEquals(BlockReason.Cause("Deep work", puck = "Desk puck"), reason.causes.single())
        assertNull(blockReason(paired.copy(nfcTags = emptyList()), app)?.causes?.single()?.puck)
    }
}
