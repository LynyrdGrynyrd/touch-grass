package com.andebugulin.nfcguard.ui.puck

import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.DayStats
import com.andebugulin.nfcguard.Mode
import com.andebugulin.nfcguard.StatsLog
import com.andebugulin.nfcguard.service.BlockerService.Enforcement
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SessionFinishTest {
    private val mode = Mode("s", "Studio", listOf("news"), tapToToggle = true)
    private val on = AppState(modes = listOf(mode), activeModes = setOf("s"), puckStartedAt = mapOf("s" to 42L))
    private val off = on.copy(activeModes = emptySet(), puckStartedAt = emptyMap())
    private val state = MutableStateFlow(on)
    private val report = MutableStateFlow<Enforcement?>(on.expectedRules())
    private val idle = MutableStateFlow(false)
    private var access = true
    private var log = StatsLog(mapOf("2026-05-01" to DayStats(mapOf("news" to 3))), 49)

    private fun TestScope.make() = TapFeedback(backgroundScope, state, report, idle, { access },
        { currentTime }, { log }, { 42L + 84L * 60000 }) {
        log = log.copy(completedPuckSessions = log.completedPuckSessions + 1)
    }

    @Test fun returnRequiresOneFreshForegroundConfirmation() = runTest {
        val taps = make()
        taps.toggled(mode, true, false)
        runCurrent()
        val message = taps.notice.value!!
        assertFalse(taps.takePulse(message, false))
        assertFalse(taps.mayReturnHome(message))
        assertTrue(taps.takePulse(message, true))
        assertFalse(taps.mayReturnHome(message))
        advanceTimeBy(1400)
        assertTrue(taps.mayReturnHome(message))
        access = false
        assertFalse(taps.mayReturnHome(message))
        access = true
        state.value = off
        assertFalse(taps.mayReturnHome(message))
        state.value = on
        report.value = null
        assertFalse(taps.mayReturnHome(message))
        report.value = on.expectedRules()
        taps.stayHere()
        assertFalse(taps.mayReturnHome(message))
        assertFalse(taps.takePulse(message, true))
    }

    @Test fun expireEvenWhenAndroidDelaysTheCallback() = runTest {
        val taps = make()
        taps.toggled(mode, true, false)
        runCurrent()
        val message = taps.notice.value!!
        taps.takePulse(message, true)
        advanceTimeBy(2550)
        assertFalse(taps.mayReturnHome(message))
        assertNull(taps.finish.value)
    }

    @Test fun confirmedStopShowsOneFoxAndOnlyTheAttemptsDuringTheSession() = runTest {
        val taps = make()
        taps.toggled(mode, true, false)
        runCurrent()
        log = log.copy(days = mapOf("2026-05-01" to DayStats(mapOf("news" to 6)),
            "2026-05-02" to DayStats(mapOf("video" to 4))))
        state.value = off
        taps.toggled(mode, false, true, 42L)
        advanceTimeBy(200)
        assertNull(taps.finish.value)
        report.value = null
        idle.value = true
        runCurrent()
        val message = taps.notice.value!!
        assertEquals(SessionFinish(message.id, "Studio", 84, 7, 50), taps.finish.value)
        assertTrue(taps.takePulse(message, true))
        advanceTimeBy(1400)
        assertFalse(taps.mayReturnHome(message))
        advanceTimeBy(1800)
        assertEquals(50, taps.finish.value?.sessions)
        taps.dismiss()
        assertNull(taps.finish.value)
        assertEquals(50, log.completedPuckSessions)
    }

    @Test fun restartOmitsUnavailableMetricsAndAnotherScanClearsTheCard() = runTest {
        val taps = make()
        report.value = null
        idle.value = true
        state.value = off
        taps.toggled(mode, false, true, Long.MAX_VALUE)
        runCurrent()
        assertEquals(null, taps.finish.value!!.minutes)
        assertNull(taps.finish.value!!.attempts)
        taps.unreadable()
        assertNull(taps.finish.value)
    }

    @Test fun unverifiedStopNeverShowsACard() = runTest {
        val taps = make()
        state.value = off
        taps.toggled(mode, false, true, 42L)
        advanceTimeBy(4000)
        assertNull(taps.finish.value)
        assertEquals(49, log.completedPuckSessions)
    }

    @Test fun leavingWhileStoppingKeepsOnlyTheConfirmedProgress() = runTest {
        val taps = make()
        state.value = off
        taps.toggled(mode, false, true, 42L)
        advanceTimeBy(200)
        assertEquals(TapStage.ENDING, taps.notice.value?.stage)
        taps.onBackground()
        assertNull(taps.notice.value)
        idle.value = true
        report.value = null
        runCurrent()
        assertEquals(50, log.completedPuckSessions)
        assertEquals(TapOutcome.CONFIRMED, taps.responses.value.single().outcome)
        assertNull(taps.finish.value)
        assertNull(taps.notice.value)
        advanceTimeBy(4_000)
        assertEquals(50, log.completedPuckSessions)
    }

    @Test fun aScanQueuedBeforeLeavingCannotPresentAfterReturningButAFreshOneCan() = runTest {
        val taps = make()
        val firstRead = currentTime
        advanceTimeBy(50)
        taps.onBackground()
        advanceTimeBy(100)
        state.value = off
        taps.toggled(mode, false, true, 42L, receivedAt = firstRead)
        advanceTimeBy(200)
        assertNull(taps.notice.value)
        idle.value = true
        report.value = null
        runCurrent()
        assertNull(taps.finish.value)
        assertNull(taps.notice.value)
        assertEquals(50, log.completedPuckSessions)

        advanceTimeBy(1_200)
        state.value = on
        report.value = on.expectedRules()
        idle.value = false
        taps.toggled(mode, true, false)
        runCurrent()
        val fresh = taps.notice.value!!
        assertTrue(taps.takePulse(fresh, foreground = true))
        taps.onBackground()
        advanceTimeBy(1_400)
        assertFalse(taps.mayReturnHome(fresh))
        assertNull(taps.notice.value)
    }

    @Test fun leavingAfterConfirmationClearsTheRecapAndAnyPendingPulse() = runTest {
        val taps = make()
        state.value = off
        report.value = null
        idle.value = true
        taps.toggled(mode, false, true, 42L)
        runCurrent()
        val stop = taps.notice.value!!
        assertNotNull(taps.finish.value)
        taps.onBackground()
        assertNull(taps.finish.value)
        assertFalse(taps.takePulse(stop, foreground = true))
        assertEquals(50, log.completedPuckSessions)
    }

    @Test fun aStartConfirmedInTheBackgroundIsQuietAndStillCountsAtTheNextStop() = runTest {
        val taps = make()
        report.value = null
        taps.toggled(mode, true, false)
        advanceTimeBy(200)
        taps.onBackground()
        report.value = on.expectedRules()
        runCurrent()
        assertNull(taps.notice.value)
        assertEquals(TapOutcome.CONFIRMED, taps.responses.value.single().outcome)

        advanceTimeBy(2_000)
        state.value = off
        report.value = null
        idle.value = true
        taps.toggled(mode, false, previouslyEnforced = false, previousStart = 42L)
        runCurrent()
        assertEquals(50, taps.finish.value?.sessions)
        assertEquals(50, log.completedPuckSessions)
    }

    @Test fun doNotGuessAfterHistoryIsPruned() {
        assertNull(AttemptBaseline(log).delta(StatsLog()))
    }
}
