package com.andebugulin.nfcguard.ui.puck

import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.Mode
import com.andebugulin.nfcguard.service.BlockerService.Enforcement
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TapFeedbackTest {
    private val study = Mode("s", "Study", listOf("example.news"), tapToToggle = true)
    private val work = Mode("w", "Work", listOf("example.mail"))
    private val on = AppState(modes = listOf(study, work), activeModes = setOf("s"),
        puckStartedAt = mapOf("s" to 42L))
    private val off = on.copy(activeModes = emptySet(), puckStartedAt = emptyMap())
    private val state = MutableStateFlow(on)
    private val report = MutableStateFlow<Enforcement?>(null)
    private val idle = MutableStateFlow(false)
    private var completions = 0
    private fun TestScope.feedback(access: Boolean = true) =
        TapFeedback(backgroundScope, state, report, idle, { access }, { currentTime }) { completions++ }

    @Test fun `a foreground permission change retires obsolete notices without replaying success`() = runTest {
        var granted = false
        val feedback = TapFeedback(backgroundScope, state, report, idle, { granted }, { currentTime }) {}
        report.value = on.expectedRules()
        feedback.toggled(study, true, false)
        runCurrent()
        val needsAccess = requireNotNull(feedback.notice.value)
        assertEquals(TapStage.NEEDS_ACCESS, needsAccess.stage)
        granted = true
        feedback.recheckAccess(needsAccess)
        assertNull(feedback.notice.value)
        feedback.toggled(study, true, false)
        runCurrent()
        val started = requireNotNull(feedback.notice.value)
        assertEquals(TapStage.STARTED, started.stage)
        feedback.recheckAccess(needsAccess)
        assertEquals(started, feedback.notice.value)
        granted = false
        feedback.recheckAccess(started)
        assertNull(feedback.notice.value)
        assertFalse(feedback.takePulse(started, true))
    }

    @Test fun `extended controls stay available and never force an early launcher exit`() = runTest {
        var access = false
        val feedback = TapFeedback(backgroundScope, state, report, idle, { access }, { currentTime },
            noticeDuration = { base, controls -> if (controls) 10_000L else base.toLong() }) {}
        feedback.toggled(study, true, false)
        advanceTimeBy(9_999)
        assertEquals(TapStage.NEEDS_ACCESS, feedback.notice.value?.stage)
        advanceTimeBy(2)
        assertNull(feedback.notice.value)
        access = true
        report.value = on.expectedRules()
        feedback.toggled(study, true, false)
        runCurrent()
        val item = requireNotNull(feedback.notice.value)
        assertTrue(feedback.takePulse(item, true))
        advanceTimeBy(1_400)
        assertFalse(feedback.mayReturnHome(item))
        state.value = off
        runCurrent()
        assertNull(feedback.notice.value)
    }

    @Test fun `only the exact service report acknowledges the tap and it pulses once`() = runTest {
        val feedback = feedback()
        feedback.toggled(study, starting = true, previouslyEnforced = false)
        advanceTimeBy(200)
        val pending = feedback.notice.value!!
        assertEquals(TapStage.STARTING, pending.stage)
        assertFalse(feedback.takePulse(pending, foreground = true))
        val expected = on.expectedRules()
        report.value = expected.copy(modes = setOf("w"))
        runCurrent()
        assertEquals(pending, feedback.notice.value)
        report.value = expected.copy(rule = expected.rule.copy(apps = setOf("other.app")))
        runCurrent()
        assertEquals(pending, feedback.notice.value)
        report.value = expected
        runCurrent()
        val success = feedback.notice.value!!
        assertEquals(TapStage.STARTED, success.stage)
        assertEquals(1, success.appCount)
        assertFalse(feedback.takePulse(success, foreground = false))
        advanceTimeBy(150)
        assertTrue(feedback.takePulse(success, foreground = true))
        assertFalse(feedback.takePulse(success, foreground = true))
        report.value = null
        runCurrent()
        assertNull(feedback.notice.value)
        report.value = expected
        runCurrent()
        assertNull(feedback.notice.value)
        assertEquals(0, completions)
    }

    @Test fun `no success for missing access even with a matching report`() = runTest {
        val feedback = feedback(access = false)
        report.value = on.expectedRules()
        feedback.toggled(study, true, false)
        runCurrent()
        assertEquals(TapStage.NEEDS_ACCESS, feedback.notice.value?.stage)
        assertFalse(feedback.takePulse(feedback.notice.value!!, foreground = true))
    }

    @Test fun `a late report dismisses the warning without a stale pulse`() = runTest {
        val feedback = feedback()
        feedback.toggled(study, true, false)
        advanceTimeBy(3_600)
        assertEquals(TapStage.UNCONFIRMED, feedback.notice.value?.stage)
        report.value = on.expectedRules()
        runCurrent()
        assertNull(feedback.notice.value)
    }

    @Test fun `an interrupted start and an unverified stop never grow the meadow`() = runTest {
        val feedback = feedback()
        feedback.toggled(study, true, false)
        advanceTimeBy(200)
        state.value = off
        feedback.toggled(study, false, false, 42L)
        report.value = on.expectedRules()
        advanceTimeBy(200)
        assertEquals(TapStage.ENDING, feedback.notice.value?.stage)
        idle.value = true
        runCurrent()
        // One half of the service update is insufficient while the prior report remains visible.
        assertEquals(TapStage.ENDING, feedback.notice.value?.stage)
        report.value = null
        runCurrent()
        assertEquals(TapStage.CANCELLED, feedback.notice.value?.stage)
        assertFalse(feedback.takePulse(feedback.notice.value!!, foreground = true))
        assertEquals(0, completions)
    }

    @Test fun `the first stop signal grows exactly one flower after a confirmed start`() = runTest {
        val feedback = feedback()
        report.value = on.expectedRules()
        feedback.toggled(study, true, false)
        advanceTimeBy(10_000)
        assertNull(feedback.notice.value)
        state.value = off
        report.value = null
        feedback.toggled(study, false, false, 42L)
        advanceTimeBy(300)
        assertEquals(0, completions)
        idle.value = true
        runCurrent()
        val success = feedback.notice.value!!
        assertEquals(TapStage.ENDED, success.stage)
        assertTrue(feedback.takePulse(success, foreground = true))
        assertFalse(feedback.takePulse(success, foreground = true))
        idle.value = false
        runCurrent()
        idle.value = true
        runCurrent()
        assertEquals(1, completions)
    }

    @Test fun `when another mode remains wait for its rule and name it`() = runTest {
        val feedback = feedback()
        state.value = off.copy(activeModes = setOf("w"))
        feedback.toggled(study, false, true, 42L)
        advanceTimeBy(300)
        assertEquals(TapStage.ENDING, feedback.notice.value?.stage)
        report.value = state.value.expectedRules()
        runCurrent()
        assertEquals(TapStage.ENDED, feedback.notice.value?.stage)
        assertEquals(listOf("Work"), feedback.notice.value?.remaining)
        advanceTimeBy(950)
        assertFalse(feedback.takePulse(feedback.notice.value!!, foreground = true))
        assertEquals(1, completions)
    }

    @Test fun `identifying another tag while stopping preserves credit without replacing the new message`() = runTest {
        val feedback = feedback()
        state.value = off
        feedback.toggled(study, false, true, 42L)
        advanceTimeBy(200)
        feedback.unmatched("Phone stand", active = false)
        idle.value = true
        runCurrent()
        assertEquals(1, completions)
        assertEquals(TapStage.UNLOCK_ONLY, feedback.notice.value?.stage)
        assertEquals("Phone stand", feedback.notice.value?.name)
        advanceTimeBy(4_100)
        assertNull(feedback.notice.value)
    }

    @Test fun `new session state and other scans retire old messages`() = runTest {
        val feedback = feedback()
        feedback.toggled(study, true, false)
        advanceTimeBy(190)
        state.value = off
        runCurrent()
        assertNull(feedback.notice.value)
        feedback.unavailable()
        assertEquals(TapStage.UNAVAILABLE, feedback.notice.value?.stage)
        feedback.dismiss()
        assertNull(feedback.notice.value)
    }
}
