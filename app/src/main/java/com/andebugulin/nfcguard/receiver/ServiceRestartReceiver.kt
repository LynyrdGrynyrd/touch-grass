package com.andebugulin.nfcguard.receiver

import com.andebugulin.nfcguard.data.AppLogger
import com.andebugulin.nfcguard.sync.StateSyncer

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class ServiceRestartReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        AppLogger.init(context)
        AppLogger.log("SERVICE_RESTART", "Receiver triggered: action=${intent.action}")

        try {
            ScheduleAlarmReceiver.catchUpMissedTransitions(context)
            if (StateSyncer.restartIfMissing(context)) {
                ScheduleAlarmReceiver.scheduleWatchdog(context)
            }
        } catch (e: Exception) {
            AppLogger.log("SERVICE_RESTART", "Restart failed: ${e.javaClass.simpleName} - ${e.message}")
        }
    }
}
