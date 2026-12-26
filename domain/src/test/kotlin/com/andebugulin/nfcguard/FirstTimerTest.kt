package com.andebugulin.nfcguard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FirstTimerTest {
    private val blank = AppState(nfcTags = listOf(NfcTag("desk", "Desk")))
    private fun start(state: AppState = blank, app: String = "example.news", now: Long = 1_000L) =
        FirstTimer.start(state, "m", "Quick focus", app, now)

    @Test fun createsJustOneOrdinaryTimedRuleAndKeepsAnyRegisteredTags() {
        val state = requireNotNull(start())
        val mode = state.modes.single()
        assertEquals(BlockMode.BLOCK_SELECTED, mode.blockMode)
        assertEquals(listOf("example.news"), mode.blockedApps)
        assertEquals(setOf(mode.id), state.activeModes)
        assertEquals(setOf(mode.id), state.manuallyActivatedModes)
        assertEquals(mapOf(mode.id to 301_000L), state.timedModeDeactivations)
        assertFalse(mode.tapToToggle)
        assertTrue(state.puckStartedAt.isEmpty())
        assertEquals(blank.nfcTags, state.nfcTags)
        assertNull(start(state, now = 2_000L))
        val ended = ModeActivationLogic.applyModeDeactivation(state, mode.id).newState
        assertEquals(blank.copy(modes = listOf(mode)), ended)
        assertNull(start(ended))
    }

    @Test fun aChangedSetupOrPendingReactivationCannotStartASecondRule() {
        assertNull(start(blank.copy(activeModes = setOf("other"))))
        assertNull(start(blank.copy(timedModeReactivations = mapOf("other" to 100L))))
        assertNull(start(blank.copy(schedules = listOf(Schedule("a","Study",TimeSlot(emptyList()),emptyList())))))
    }

    @Test fun rejectsEmptyCriticalOrUnboundedTargets() {
        assertNull(start(app = ""))
        assertNull(start(app = "com.android.settings"))
        assertNull(start(app = "com.android.dialer"))
        assertNull(start(now = Long.MAX_VALUE))
    }
}
