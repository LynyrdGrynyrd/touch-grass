package com.andebugulin.nfcguard.receiver

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.andebugulin.nfcguard.data.AppLogger
import com.andebugulin.nfcguard.sync.AlarmDelivery
import com.andebugulin.nfcguard.sync.StateSyncer

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        AppLogger.init(context)
        try {
            when (intent.action) {
                Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED ->
                    StateSyncer.restoreMonitoring(context)
                AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> {
                    // Android sends this on grant only. Access may already have changed again.
                    if (Build.VERSION.SDK_INT < 31 ||
                        !AlarmDelivery.canDeliverExactly(context.getSystemService(AlarmManager::class.java))
                    ) return
                    StateSyncer.refreshAlarms(context)
                }
                else -> return
            }
            AppLogger.log("BOOT", "Monitoring reconciled for ${intent.action}")
        } catch (e: Exception) {
            AppLogger.log("BOOT", "Restoration failed: ${e.javaClass.simpleName}")
        }
    }
}
