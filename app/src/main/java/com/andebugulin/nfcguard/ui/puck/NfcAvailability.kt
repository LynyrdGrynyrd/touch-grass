package com.andebugulin.nfcguard.ui.puck

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.nfc.NfcAdapter
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

internal enum class NfcAvailability { UNAVAILABLE, OFF, READY }

internal val LocalTagReader = staticCompositionLocalOf<NfcAvailability?> { null }

private fun Context.nfcAvailability(): NfcAvailability =
    when (runCatching { NfcAdapter.getDefaultAdapter(this)?.isEnabled }.getOrNull()) {
        null -> NfcAvailability.UNAVAILABLE
        false -> NfcAvailability.OFF
        true -> NfcAvailability.READY
    }

/** Quick Settings can change NFC without pausing the Activity. */
@Composable
internal fun rememberNfcAvailability(): NfcAvailability {
    LocalTagReader.current?.let { return it }
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var status by remember(context) { mutableStateOf(context.nfcAvailability()) }
    DisposableEffect(context, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) status = context.nfcAvailability()
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                status = context.nfcAvailability()
            }
        }
        // NFC runs under a separate privileged UID. Read the adapter directly, never intent extras.
        ContextCompat.registerReceiver(
            context, receiver, IntentFilter(NfcAdapter.ACTION_ADAPTER_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED
        )
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            context.unregisterReceiver(receiver)
        }
    }
    return status
}

internal fun Context.openNfcSettings() {
    // Some manufacturers don't expose a dedicated NFC panel.
    runCatching { startActivity(Intent(Settings.ACTION_NFC_SETTINGS)) }
        .recoverCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) }
}
