package com.andebugulin.nfcguard.sync

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.data.AppLogger
import com.andebugulin.nfcguard.receiver.ScheduleAlarmReceiver
import java.util.Date

/** Shared with the receiver. Keep action strings and request codes stable across upgrades. */
internal object TimedAlarms {
    const val DEACTIVATE = "com.andebugulin.nfcguard.TIMED_DEACTIVATE_MODE"
    const val REACTIVATE = "com.andebugulin.nfcguard.TIMED_REACTIVATE_MODE"
    const val END_SCHEDULE = "com.andebugulin.nfcguard.END_HELD_SCHEDULE"
    const val MODE_ID = "mode_id"

    private enum class Kind(val action: String, val prefix: String) {
        STOP(DEACTIVATE, "timed_"),
        RESUME(REACTIVATE, "reactivate_"),
        /** Keyed by schedule. The other two are keyed by mode. */
        END(END_SCHEDULE, "held_end_")
    }

    fun sync(context: Context, old: AppState, new: AppState) {
        syncDeadlines(context, Kind.STOP, old.timedModeDeactivations, new.timedModeDeactivations)
        syncDeadlines(context, Kind.RESUME, old.timedModeReactivations, new.timedModeReactivations)
        syncDeadlines(context, Kind.END, old.heldScheduleEnds, new.heldScheduleEnds)
    }

    private fun syncDeadlines(
        context: Context,
        kind: Kind,
        old: Map<String, Long>,
        new: Map<String, Long>
    ) {
        new.forEach { (modeId, deadline) ->
            if (old[modeId] != deadline) update(context, kind, modeId, deadline)
        }
        old.keys.forEach { modeId ->
            if (modeId !in new) update(context, kind, modeId, deadline = null)
        }
    }

    /** A removed deadline cancels the existing alarm without creating a new pending intent. */
    private fun update(context: Context, kind: Kind, modeId: String, deadline: Long?) {
        try {
            val intent = Intent(context, ScheduleAlarmReceiver::class.java)
                .setAction(kind.action)
                .putExtra(MODE_ID, modeId)
            val flag = if (deadline == null) PendingIntent.FLAG_NO_CREATE else PendingIntent.FLAG_UPDATE_CURRENT
            val operation = PendingIntent.getBroadcast(
                context, (kind.prefix + modeId).hashCode(), intent, flag or PendingIntent.FLAG_IMMUTABLE
            ) ?: return

            val manager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            if (deadline == null) {
                manager.cancel(operation)
            } else {
                AlarmDelivery.schedule(manager, deadline, operation)
                AppLogger.log("TIMER", "Scheduled $kind for mode $modeId at ${Date(deadline)}")
            }
        } catch (e: Exception) {
            // One failed update must not prevent the other timers from being reconciled.
            AppLogger.log("TIMER", "Error updating $kind for mode $modeId: ${e.message}")
        }
    }
}
