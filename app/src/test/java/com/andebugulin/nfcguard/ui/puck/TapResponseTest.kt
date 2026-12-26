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
class TapResponseTest {
    private val study = Mode("s", "Study", listOf("example.news"), tapToToggle = true)
    private val on = AppState(modes = listOf(study), activeModes = setOf(study.id),
        puckStartedAt = mapOf(study.id to 42L))
    private val off = AppState(modes = listOf(study))
    private val state = MutableStateFlow(on)
    private val report = MutableStateFlow<Enforcement?>(null)
    private val idle = MutableStateFlow(false)
    private var completions = 0
    private var access = true
    private fun TestScope.feedback() =
        TapFeedback(backgroundScope, state, report, idle, { access }, { currentTime }) { completions++ }

    @Test fun measuresFromReceiptThroughConfirmationAndExcludesOtherStickerFeedback() = runTest {
        val feedback = feedback()
        feedback.unreadable()
        feedback.unavailable()
        feedback.unmatched("Desk", active = false)
        feedback.unmatched(null, active = true)
        advanceTimeBy(55)
        feedback.toggled(study, true, false, receivedAt = 0L)
        advanceTimeBy(230)
        assertTrue(feedback.responses.value.isEmpty())
        feedback.dismiss()
        report.value = on.expectedRules()
        runCurrent()
        assertNull(feedback.notice.value)
        val start = TapResponse(true, 285, TapOutcome.CONFIRMED)
        assertEquals(listOf(start), feedback.responses.value)

        state.value = off
        feedback.toggled(study, false, false, previousStart = 42L)
        advanceTimeBy(100)
        idle.value = true
        runCurrent()
        assertEquals(0, completions)
        assertEquals(listOf(start), feedback.responses.value)
        advanceTimeBy(10)
        report.value = null
        runCurrent()
        assertEquals(1, completions)
        assertEquals(listOf(TapResponse(false, 110, TapOutcome.CONFIRMED), start), feedback.responses.value)
    }

    @Test fun accessAndTimeoutRemainDistinctAndALateReportCannotRewriteTheResult() = runTest {
        val feedback = feedback()
        access = false
        feedback.toggled(study, true, false)
        runCurrent()
        access = true
        feedback.toggled(study, true, false)
        advanceTimeBy(TAP_CONFIRMATION_TIMEOUT_MS + 250)
        report.value = on.expectedRules()
        runCurrent()
        assertEquals(listOf(
            TapResponse(true, TAP_CONFIRMATION_TIMEOUT_MS, TapOutcome.TIMED_OUT),
            TapResponse(true, 0, TapOutcome.NEEDS_ACCESS)
        ), feedback.responses.value)
        assertNull(feedback.notice.value)
    }

    @Test fun clearingDuringARequestDoesNotEraseItsPulseOrRecordItLater() = runTest {
        val feedback = feedback()
        feedback.toggled(study, true, false)
        advanceTimeBy(200)
        feedback.clearResponses()
        report.value = on.expectedRules()
        runCurrent()
        assertTrue(feedback.takePulse(feedback.notice.value!!, foreground = true))
        assertTrue(feedback.responses.value.isEmpty())
        state.value = off
        report.value = null
        idle.value = true
        feedback.toggled(study, false, false, previousStart = 42L)
        runCurrent()
        assertEquals(listOf(TapResponse(false, 0, TapOutcome.CONFIRMED)), feedback.responses.value)
        assertEquals(1, completions)
        feedback.clearResponses()
        assertTrue(feedback.responses.value.isEmpty())
    }

    @Test fun rapidRestartBeforeTheObserverRunsRetiresBothOldRequests() = runTest {
        val feedback = feedback()
        feedback.toggled(study, true, false)
        state.value = off
        feedback.toggled(study, false, false, previousStart = 42L)
        state.value = on.copy(puckStartedAt = mapOf(study.id to 43L))
        feedback.toggled(study, true, false)
        report.value = on.expectedRules()
        runCurrent()
        assertEquals(listOf(
            TapResponse(true, 0, TapOutcome.CONFIRMED),
            TapResponse(false, 0, TapOutcome.INTERRUPTED),
            TapResponse(true, 0, TapOutcome.INTERRUPTED)
        ), feedback.responses.value)
        assertEquals(TapStage.STARTED, feedback.notice.value?.stage)
        assertEquals(0, completions)
    }

    @Test fun anExternalRestartWithIdenticalRulesCannotConfirmTheOldTap() = runTest {
        val feedback = feedback()
        feedback.toggled(study, true, false)
        advanceTimeBy(200)
        state.value = on.copy(puckStartedAt = mapOf(study.id to 43L))
        report.value = on.expectedRules()
        runCurrent()
        assertNull(feedback.notice.value)
        assertEquals(listOf(TapResponse(true, 200, TapOutcome.INTERRUPTED)), feedback.responses.value)
    }

    @Test fun idleCannotConfirmAStartAndAnInvalidatedReportCannotPulse() = runTest {
        val feedback = feedback()
        idle.value = true
        report.value = on.expectedRules()
        feedback.toggled(study, true, false)
        advanceTimeBy(230)
        assertTrue(feedback.responses.value.isEmpty())
        assertEquals(TapStage.STARTING, feedback.notice.value?.stage)
        idle.value = false
        runCurrent()
        val success = feedback.notice.value!!
        assertEquals(TapStage.STARTED, success.stage)
        // Invalidate before Compose gets a frame or the banner watcher runs.
        report.value = null
        assertFalse(feedback.takePulse(success, foreground = true))
        report.value = on.expectedRules()
        assertFalse(feedback.takePulse(success, foreground = true))
        assertEquals(listOf(TapResponse(true, 230, TapOutcome.CONFIRMED)), feedback.responses.value)
    }

    @Test fun keepsOnlyTheLatestTwentyOutcomesAndARecreatedOwnerStartsEmpty() = runTest {
        val feedback = feedback()
        access = false
        repeat(25) { index ->
            advanceTimeBy(index + 1L)
            feedback.toggled(study, true, false, receivedAt = currentTime - (index + 1))
            runCurrent()
        }
        assertEquals((25L downTo 6L).map { TapResponse(true, it, TapOutcome.NEEDS_ACCESS) },
            feedback.responses.value)
        assertTrue(this.feedback().responses.value.isEmpty())
    }
}
