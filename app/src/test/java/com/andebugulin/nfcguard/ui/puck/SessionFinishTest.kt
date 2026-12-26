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

    @Test fun doNotGuessAfterHistoryIsPruned() {
        assertNull(AttemptBaseline(log).delta(StatsLog()))
    }
}
