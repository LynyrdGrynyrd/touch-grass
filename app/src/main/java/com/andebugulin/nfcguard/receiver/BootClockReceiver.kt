package com.andebugulin.nfcguard.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.andebugulin.nfcguard.data.DeviceClock

/** Runs before the first unlock. Focus settings and the log are still encrypted, so it only reads the clock. */
class BootClockReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_LOCKED_BOOT_COMPLETED) DeviceClock.rememberBoot(context)
    }
}
