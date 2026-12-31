package com.andebugulin.nfcguard.service

import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.testing.schedule
import java.util.Calendar
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FocusMonitoringTest {
    @Test fun `idle enforcement sleeps until signaled and active checks keep their cadence`() = runTest {
        val monitor = ForegroundMonitor()
        val checks = mutableListOf<Long>()
        var active = false
        val job = launch {
            monitor.run {
                checks.add(currentTime)
                active
            }
        }

        monitor.requestCheck()
        advanceTimeBy(60_000)
        assertEquals(listOf(0L), checks)

        active = true
        monitor.requestCheck()
        advanceTimeBy(1_100)
        assertEquals(listOf(0L, 60_000L, 60_500L, 61_000L), checks)

        // A screen-off signal interrupts the timeout instead of waiting for the next tick.
        active = false
        monitor.requestCheck()
        advanceTimeBy(60_000)
        assertEquals(61_100L, checks.last())
        assertEquals(5, checks.size)
        job.cancelAndJoin()
    }

    @Test fun `a change during a slow check is delivered once when it finishes`() = runTest {
        val monitor = ForegroundMonitor()
        val checks = mutableListOf<Long>()
        val job = launch {
            monitor.run {
                checks.add(currentTime)
                kotlinx.coroutines.delay(100L)
                false
            }
        }
        monitor.requestCheck()
        advanceTimeBy(50)
        repeat(5) { monitor.requestCheck() }
        advanceTimeBy(1_000)
        assertEquals(listOf(0L, 100L), checks)
        job.cancelAndJoin()
    }

    @Test fun `timer edits cancel old waits and the first of the remaining deadlines wins`() = runTest {
        val state = MutableStateFlow(AppState(timedModeDeactivations = mapOf("first" to 2_000L)))
        val checks = mutableListOf<Long>()
        val job = launch { watchFocusDeadlines(state, { currentTime }) { checks.add(currentTime) } }
        advanceTimeBy(1_000)
        state.value = AppState(
            timedModeDeactivations = mapOf("first" to 7_000L),
            timedModeReactivations = mapOf("second" to 4_000L)
        )
        advanceTimeBy(60_000)
        assertEquals(listOf(0L, 1_000L, 4_000L, 7_000L), checks)
        job.cancelAndJoin()
    }

    @Test fun `wake catches up missed work without busy looping on a stale deadline`() = runTest {
        val state = MutableStateFlow(AppState(timedModeReactivations = mapOf("m1" to 5_000L)))
        val checks = mutableListOf<Long>()
        val job = launch { watchFocusDeadlines(state, { currentTime }) { checks.add(currentTime) } }
        runCurrent()
        job.cancelAndJoin()
        advanceTimeBy(10_000)
        val awake = launch { watchFocusDeadlines(state, { currentTime }) { checks.add(currentTime) } }
        advanceTimeBy(60_000)
        assertEquals(listOf(0L, 10_000L), checks)
        awake.cancelAndJoin()
    }

    @Test fun `a schedule held through a clock change wakes at its real end`() = runTest {
        val state = MutableStateFlow(AppState(heldScheduleEnds = mapOf("s1" to 3_000L)))
        val checks = mutableListOf<Long>()
        val job = launch { watchFocusDeadlines(state, { currentTime }) { checks.add(currentTime) } }
        advanceTimeBy(60_000)
        assertEquals(listOf(0L, 3_000L), checks)
        job.cancelAndJoin()
    }

    @Test fun `overnight schedule only wakes at its start and next morning end`() = runTest {
        val origin = Calendar.getInstance().apply {
            clear()
            set(2026, Calendar.JANUARY, 5, 21, 59, 59) // Monday
        }.timeInMillis
        val state = MutableStateFlow(AppState(schedules = listOf(schedule(day = 1, startHour = 22, endHour = 7))))
        val checks = mutableListOf<Long>()
        val job = launch { watchFocusDeadlines(state, { origin + currentTime }) { checks.add(currentTime) } }
        advanceTimeBy(10 * 60 * 60_000L)
        assertEquals(listOf(0L, 1_000L, 1_000L + 9 * 60 * 60_000L), checks)
        job.cancelAndJoin()
    }
}
