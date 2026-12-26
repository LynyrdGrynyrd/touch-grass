package com.andebugulin.nfcguard.ui.puck

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

internal const val BREEZE_MILLIS = 8_000
internal const val BREEZE_FRAMES = 240

/** Both the Compose screens and the service window respond while already on screen. */
internal fun Context.allowsMeadowMotion(): Boolean {
    val power = getSystemService(PowerManager::class.java)
    return power.isInteractive && !power.isPowerSaveMode &&
        Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
}

internal fun Context.observeMeadowMotion(onChange: () -> Unit): () -> Unit {
    val power = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = onChange()
    }
    val scale = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = onChange()
    }
    ContextCompat.registerReceiver(this, power, IntentFilter().apply {
        addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        addAction(Intent.ACTION_SCREEN_ON)
        addAction(Intent.ACTION_SCREEN_OFF)
    }, ContextCompat.RECEIVER_NOT_EXPORTED)
    contentResolver.registerContentObserver(
        Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, scale
    )
    return {
        unregisterReceiver(power)
        contentResolver.unregisterContentObserver(scale)
    }
}

@Composable
internal fun systemAllowsMeadowMotion(): Boolean {
    val context = LocalContext.current
    var enabled by remember(context) { mutableStateOf(context.allowsMeadowMotion()) }
    DisposableEffect(context) {
        val stop = context.observeMeadowMotion { enabled = context.allowsMeadowMotion() }
        onDispose { stop() }
    }
    return enabled
}

/** Sample at 30 drawings per second at normal speed, even on high-refresh displays. */
@Composable
internal fun rememberBreeze(): State<Float> {
    val clock = rememberInfiniteTransition(label = "Meadow")
    val frame = clock.animateFloat(0f, BREEZE_FRAMES.toFloat(),
        infiniteRepeatable(tween(BREEZE_MILLIS, easing = LinearEasing)), label = "Breeze")
    return remember(frame) {
        derivedStateOf { frame.value.toInt() / BREEZE_FRAMES.toFloat() }
    }
}
