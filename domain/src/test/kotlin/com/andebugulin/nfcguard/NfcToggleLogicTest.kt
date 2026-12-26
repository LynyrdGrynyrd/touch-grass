package com.andebugulin.nfcguard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import com.andebugulin.nfcguard.NfcToggleLogic.Outcome

class NfcToggleLogicTest {
    private val focus = Mode("focus", "Focus", listOf("example.app"),
        nfcTagIds = listOf("aabb"), tapToToggle = true)
    private val baseline = AppState(modes = listOf(focus), nfcTags = listOf(NfcTag("aabb", "Puck")))

    @Test fun pairedTagStartsAndStopsOnlyItsMode() {
        val other = Mode("other", "Other", listOf("example.other"))
        val original = baseline.copy(modes = listOf(focus, other), activeModes = setOf(other.id))
        val started = NfcToggleLogic.apply(original, "aabb")
        assertEquals(Outcome.BLOCKED, started.outcome)
        assertEquals(setOf(focus.id, other.id), started.state.activeModes)
        val stopped = NfcToggleLogic.apply(started.state, "aabb")
        assertEquals(Outcome.UNBLOCKED, stopped.outcome)
        assertEquals(original, stopped.state)
    }

    @Test fun unregisteredUnknownAndStockTagsStayOnOriginalRoute() {
        for ((state, tag) in listOf(
            baseline.copy(nfcTags = emptyList()) to "aabb",
            baseline to "another",
            baseline to "ANY",
            baseline.copy(modes = listOf(focus.copy(tapToToggle = false))) to "aabb"
        )) {
            val decision = NfcToggleLogic.apply(state, tag)
            assertEquals(Outcome.USE_STOCK_UNLOCK, decision.outcome)
            assertSame(state, decision.state)
        }
    }

    @Test fun doesNotDisableAScheduleOrBypassTimedOrAmbiguousTags() {
        val active = baseline.copy(activeModes = setOf(focus.id))
        val schedule = Schedule("s", "Schedule", TimeSlot(emptyList()), listOf(focus.id))
        for (state in listOf(
            active.copy(schedules = listOf(schedule), activeSchedules = setOf("s")),
            active.copy(modes = listOf(focus.copy(tagUnlockLimits = mapOf("aabb" to 5L)))),
            active.copy(modes = listOf(focus, focus.copy(id = "other", tapToToggle = false))),
            active.copy(modes = listOf(focus.copy(nfcTagIds = listOf("aabb", "ccdd"))))
        )) {
            val decision = NfcToggleLogic.apply(state, "aabb")
            assertEquals(Outcome.UNAVAILABLE, decision.outcome)
            assertSame(state, decision.state)
        }
    }

    @Test fun usesUpstreamModeConflictPolicy() {
        val alternate = Mode("alternate", "Allow", emptyList(), BlockMode.ALLOW_SELECTED)
        val state = baseline.copy(modes = listOf(focus, alternate), activeModes = setOf(alternate.id))
        val decision = NfcToggleLogic.apply(state, "aabb")
        assertEquals(Outcome.UNAVAILABLE, decision.outcome)
        assertSame(state, decision.state)
    }

    @Test fun sameTagRequiresAGapBetweenReads() {
        val gate = NfcScanGate()
        assertEquals(true, gate.accept("aabb", 10))
        assertEquals(false, gate.accept("aabb", 60))
        assertEquals(false, gate.accept("aabb", 800))
        assertEquals(true, gate.accept("aabb", 1750))
        assertEquals(true, gate.accept("different", 1751))
    }

    @Test fun interleavedPucksEachNeedTheirOwnQuietPeriod() {
        val gate = NfcScanGate()
        assertEquals(true, gate.accept("desk", 10))
        assertEquals(true, gate.accept("bed", 25))
        assertEquals(false, gate.accept("desk", 60))
        assertEquals(false, gate.accept("bed", 200))
        assertEquals(false, gate.accept("desk", 1009))
        assertEquals(true, gate.accept("bed", 1150))
        assertEquals(true, gate.accept("desk", 1959))
    }
}
