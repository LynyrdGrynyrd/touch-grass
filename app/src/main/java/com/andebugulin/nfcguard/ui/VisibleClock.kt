package com.andebugulin.nfcguard.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.andebugulin.nfcguard.AppState
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.time.Instant
import java.time.ZoneId

@Composable
internal fun visibleClock(state: AppState): State<Long> =
    visibleClock(state.timedModeDeactivations.values + state.timedModeReactivations.values)

/** Refresh at local midnight and each time a visible timer changes its displayed minute. */
@Composable
internal fun visibleClock(minuteAnchors: List<Long> = emptyList()): State<Long> {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    return produceState(System.currentTimeMillis(), lifecycle, minuteAnchors) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                value = System.currentTimeMillis()
                delay(nextClockDelay(value, minuteAnchors, ZoneId.systemDefault()))
            }
        }
    }
}

internal fun nextClockDelay(now: Long, minuteAnchors: List<Long>, zone: ZoneId): Long {
    val tomorrow = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().plusDays(1)
    val midnight = tomorrow.atStartOfDay(zone).toInstant().toEpochMilli()
    val nextTick = minuteAnchors.minOfOrNull { 60_000L - Math.floorMod(now - it, 60_000L) }
    return minOf(nextTick ?: Long.MAX_VALUE, midnight - now).coerceAtLeast(1L)
}

/** A live timer should never read zero minutes before its deadline. */
internal fun remainingMinutes(end: Long, now: Long): Long =
    if (end <= now) 0L else 1L + (end - now - 1L) / 60_000L
