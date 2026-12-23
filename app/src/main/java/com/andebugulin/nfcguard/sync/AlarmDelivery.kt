package com.andebugulin.nfcguard.sync

import android.app.AlarmManager
import android.app.PendingIntent
import android.os.Build

/** Android may revoke exact-alarm access between checking it and scheduling. */
internal object AlarmDelivery {
    fun canDeliverExactly(manager: AlarmManager): Boolean =
        Build.VERSION.SDK_INT < 31 || manager.canScheduleExactAlarms()

    fun schedule(manager: AlarmManager, at: Long, operation: PendingIntent) {
        if (canDeliverExactly(manager)) {
            try {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, operation)
                return
            } catch (_: SecurityException) {
                // Revoke raced with scheduling. Keep a delayed fallback rather than dropping it.
            }
        }
        manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, operation)
    }
}
