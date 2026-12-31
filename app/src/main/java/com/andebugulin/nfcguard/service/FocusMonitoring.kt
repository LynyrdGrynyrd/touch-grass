package com.andebugulin.nfcguard.service

import android.content.Context
import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.ScheduleClock
import com.andebugulin.nfcguard.data.AppStateRepository
import com.andebugulin.nfcguard.receiver.ScheduleAlarmReceiver
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One worker handles foreground checks. Window and screen changes, new rules and
 * overlay touches wake it immediately, even when a previous check is still finishing.
 * Each check says how long it can wait for the next one if nothing happens.
 * When there's nothing to enforce it waits without a timeout.
 */
internal class ForegroundMonitor {
    private val requests = Channel<Unit>(Channel.CONFLATED)

    fun requestCheck() {
        requests.trySend(Unit)
    }

    suspend fun run(check: suspend () -> Long?) {
        requests.receive()
        while (currentCoroutineContext().isActive) {
            val wait = check()
            if (wait != null) withTimeoutOrNull(wait) { requests.receive() } else requests.receive()
        }
    }
}

/**
 * AlarmManager remains responsible for delivery during sleep or process death.
 * While awake we can also honor a deadline if Android delays its alarm. A new
 * collector immediately catches up anything missed while it was stopped.
 */
internal suspend fun watchFocusDeadlines(context: Context) {
    val app = context.applicationContext
    watchFocusDeadlines(AppStateRepository.getInstance(app).state, System::currentTimeMillis) {
        ScheduleAlarmReceiver.catchUpMissedTransitions(app)
    }
}

internal suspend fun watchFocusDeadlines(
    states: StateFlow<AppState>,
    now: () -> Long,
    reconcile: () -> Unit
) {
    states.collectLatest { state ->
        // Any edit cancels the previous wait. The receiver rechecks the
        // current state atomically, including when an alarm wins the race.
        while (currentCoroutineContext().isActive) {
            val beforeCheck = now()
            reconcile()
            if (state != states.value) break
            val next = state.nextDeadlineAfter(beforeCheck) ?: break
            delay((next - now()).coerceAtLeast(1L))
        }
    }
}

private fun AppState.nextDeadlineAfter(now: Long): Long? {
    var next = Long.MAX_VALUE
    fun consider(time: Long) {
        if (time > now && time < next) next = time
    }
    timedModeDeactivations.values.forEach(::consider)
    timedModeReactivations.values.forEach(::consider)
    heldScheduleEnds.values.forEach(::consider)
    for (schedule in schedules) {
        for (slot in schedule.timeSlot.dayTimes) {
            if (slot.day !in 1..7) continue
            consider(ScheduleClock.nextTrigger(slot, end = false, nowMillis = now))
            if (schedule.hasEndTime) consider(ScheduleClock.nextTrigger(slot, end = true, nowMillis = now))
        }
    }
    return next.takeUnless { it == Long.MAX_VALUE }
}
