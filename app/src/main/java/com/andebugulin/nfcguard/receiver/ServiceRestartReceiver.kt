package com.andebugulin.nfcguard.receiver

import com.andebugulin.nfcguard.data.AppLogger
import com.andebugulin.nfcguard.data.AppStateRepository
import com.andebugulin.nfcguard.service.BlockerService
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
            val appState = AppStateRepository.getInstance(context).current
            if (!StateSyncer.needsMonitoring(appState)) {
                AppLogger.log("SERVICE_RESTART", "No pending work, nothing to restart")
                return
            }
            if (BlockerService.isRunning()) {
                AppLogger.log("SERVICE_RESTART", "Service already running, skipping restart")
                return
            }
            AppLogger.log("SERVICE_RESTART", "Restarting service via StateSyncer (${appState.activeModes.size} active modes)")
            StateSyncer.sync(context, appState)
            ScheduleAlarmReceiver.scheduleWatchdog(context)
        } catch (e: Exception) {
            AppLogger.log("SERVICE_RESTART", "Restart failed: ${e.javaClass.simpleName} - ${e.message}")
        }
    }
}
