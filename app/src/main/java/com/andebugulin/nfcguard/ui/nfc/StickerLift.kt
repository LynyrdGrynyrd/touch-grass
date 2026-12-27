package com.andebugulin.nfcguard.ui.nfc

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay

/** The reader owns the deadline. Wake once per quiet interval and never replay a pulse on rotation. */
@Composable
internal fun rememberLiftReady(readyAt: Long, onReady: () -> Unit = {}): Boolean {
    var ready by remember(readyAt) { mutableStateOf(SystemClock.elapsedRealtime() >= readyAt) }
    val onElapsed by rememberUpdatedState(onReady)
    LaunchedEffect(readyAt) {
        if (!ready) {
            delay((readyAt - SystemClock.elapsedRealtime()).coerceAtLeast(0))
            ready = true
            onElapsed()
        }
    }
    return ready
}
