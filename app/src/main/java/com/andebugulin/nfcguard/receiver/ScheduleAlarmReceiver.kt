package com.andebugulin.nfcguard.receiver

import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.ClockReading
import com.andebugulin.nfcguard.DayTime
import com.andebugulin.nfcguard.data.AppLogger
import com.andebugulin.nfcguard.data.AppStateRepository
import com.andebugulin.nfcguard.NfcUnlockLogic
import com.andebugulin.nfcguard.ScheduleClock
import com.andebugulin.nfcguard.ScheduleClock.isOvernight
import com.andebugulin.nfcguard.ScheduleTransitions
import com.andebugulin.nfcguard.sync.AlarmDelivery
import com.andebugulin.nfcguard.sync.StateSyncer
import com.andebugulin.nfcguard.sync.TimedAlarms

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.runBlocking
import java.util.TimeZone

class ScheduleAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        AppLogger.init(context)  // Ensure logger is ready (receivers run independently)
        AppLogger.log("ALARM", "Alarm received: action=${intent.action}")

        when (intent.action) {
            ACTION_CHECK_SCHEDULE -> {
                AppLogger.log("ALARM", "Watchdog CHECK fired")
                catchUpMissedTransitions(context)
                StateSyncer.restartIfMissing(context)
                // Self-chain: schedule the next watchdog
                scheduleWatchdog(context)
            }
            ACTION_ACTIVATE_SCHEDULE, ACTION_DEACTIVATE_SCHEDULE -> {
                val scheduleId = intent.getStringExtra(EXTRA_SCHEDULE_ID) ?: return
                val day = intent.getIntExtra(EXTRA_DAY, -1)
                if (day !in 1..7) return
                val alarm = CalendarAlarm(scheduleId, day, intent.action == ACTION_ACTIVATE_SCHEDULE)
                val startDay = if (intent.hasExtra(EXTRA_START_DAY))
                    intent.getLongExtra(EXTRA_START_DAY, Long.MIN_VALUE) else null
                if (alarm.isStart) {
                    activateSpecificSchedule(context, scheduleId, day, startDay)
                } else {
                    val triggerAt = if (intent.hasExtra(EXTRA_TRIGGER_AT))
                        intent.getLongExtra(EXTRA_TRIGGER_AT, Long.MIN_VALUE) else null
                    deactivateSpecificSchedule(context, alarm, startDay, triggerAt)
                }
                // A delivery can be a no-op after an edit or a skip. Re-arm only
                // the slot still present in the current plan.
                alarm.slot(AppStateRepository.getInstance(context).current)?.let { alarm.schedule(context, it) }
            }
            TimedAlarms.DEACTIVATE, TimedAlarms.REACTIVATE, TimedAlarms.END_SCHEDULE -> {
                if (intent.getStringExtra(TimedAlarms.MODE_ID) == null) return
                // An alarm may already be in flight when the timer is cancelled
                // or extended. Treat delivery only as a prompt to check deadlines.
                catchUpMissedTransitions(context)
            }
        }
    }

    private fun activateSpecificSchedule(context: Context, scheduleId: String, day: Int, startDay: Long?) {
        AppLogger.log("ALARM", "Activating schedule $scheduleId for day $day")
        val repo = AppStateRepository.getInstance(context)

        try {
            val result = runBlocking {
                repo.updateWith { state ->
                    val r = ScheduleTransitions.applyScheduleActivation(
                        state, scheduleId, System.currentTimeMillis(), startDay, alarmWeekday = day
                    )
                    r.newState to r
                }
            }
            when (result) {
                is ScheduleTransitions.ScheduleActivationResult.ScheduleNotFound -> {
                    AppLogger.log("ALARM", "ERROR: Schedule not found: $scheduleId")
                }
                is ScheduleTransitions.ScheduleActivationResult.Skipped -> {
                    AppLogger.log("ALARM", "One scheduled start was skipped")
                }
                is ScheduleTransitions.ScheduleActivationResult.Applied -> {
                    result.conflictSkippedModeIds.forEach { skipped ->
                        val name = result.newState.modes.find { it.id == skipped }?.name ?: skipped
                        AppLogger.log("ALARM", "CONFLICT: Skipping mode $name - BLOCK/ALLOW conflict")
                    }
                    AppLogger.log("ALARM", "Schedule activated: activeModes=${result.newState.activeModes}, activeSchedules=${result.newState.activeSchedules}")
                    // Service restart, alarm reschedule, and widget refresh
                    // are dispatched by AppStateRepository via StateSyncer.
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("SCHEDULE_ALARM", "Error activating schedule: ${e.message}", e)
        }
    }

    private fun deactivateSpecificSchedule(
        context: Context, alarm: CalendarAlarm, startDay: Long?, triggerAt: Long?
    ) {
        val scheduleId = alarm.scheduleId
        val repo = AppStateRepository.getInstance(context)

        try {
            val result = runBlocking {
                repo.updateWith<ScheduleTransitions.ScheduleDeactivationResult?> { state ->
                    // Validate against the same snapshot we mutate. A user can
                    // edit this plan after Android queues an end for delivery.
                    val date = alarm.dueStartDay(state, startDay, triggerAt, System.currentTimeMillis())
                        ?: return@updateWith state to null
                    val r = ScheduleTransitions.applyScheduleDeactivation(state, scheduleId, date)
                    r.newState to r
                }
            }
            when (result) {
                null -> AppLogger.log("ALARM", "Ignored obsolete schedule end")
                is ScheduleTransitions.ScheduleDeactivationResult.ScheduleNotFound -> {
                    AppLogger.log("ALARM", "ERROR: Schedule not found: $scheduleId")
                }
                is ScheduleTransitions.ScheduleDeactivationResult.Applied -> {
                    result.keptDueToUserTimerModeIds.forEach { kept ->
                        AppLogger.log("ALARM", "Skipping timed mode $kept - user timer takes priority over schedule end")
                    }
                    AppLogger.log("ALARM", "Schedule deactivated: removed=${result.deactivatedModeIds}, kept=${result.keptDueToUserTimerModeIds}, activeModes=${result.newState.activeModes}")
                    // Side effects dispatched by AppStateRepository via StateSyncer.
                }
            }
        } catch (e: Exception) {
            AppLogger.log("ALARM", "Error deactivating schedule: ${e.message}")
        }
    }

    /** Keep the existing PendingIntent identity across edits and upgrades. */
    private data class CalendarAlarm(val scheduleId: String, val day: Int, val isStart: Boolean) {
        private val requestCode get() = scheduleId.hashCode() + day + if (isStart) 0 else 10000

        private fun intent(context: Context) = Intent(context, ScheduleAlarmReceiver::class.java).apply {
            action = if (isStart) ACTION_ACTIVATE_SCHEDULE else ACTION_DEACTIVATE_SCHEDULE
            putExtra(EXTRA_SCHEDULE_ID, scheduleId)
            putExtra(EXTRA_DAY, day)
        }

        fun slot(state: AppState): DayTime? {
            val schedule = state.schedules.find { it.id == scheduleId } ?: return null
            if (!isStart && !schedule.hasEndTime) return null
            return schedule.timeSlot.getTimeForDay(day)
        }

        /** Old alarms carry only a weekday, or a weekday and local start date. */
        fun dueStartDay(state: AppState, startDay: Long?, triggerAt: Long?, now: Long): Long? {
            val slot = slot(state) ?: return null
            // After a clock change this session has its own alarm.
            if (scheduleId in state.heldScheduleEnds) return null
            val zone = TimeZone.getDefault()
            val today = ScheduleClock.localDate(now, zone)
            val date = today.minusDays(Math.floorMod(today.dayOfWeek.value - day, 7).toLong())
            if (startDay != null && startDay != date.toEpochDay()) return null

            // Use the same overnight and DST resolution as alarm creation.
            val beforeDay = date.atStartOfDay(zone.toZoneId()).toInstant().toEpochMilli() - 1
            val end = ScheduleClock.nextTrigger(slot, end = true, nowMillis = beforeDay, timeZone = zone)
            if (end > now || (triggerAt != null && triggerAt != end)) return null
            if ((state.scheduleLastStartedAt[scheduleId] ?: Long.MIN_VALUE) >= end) return null
            return date.toEpochDay()
        }

        fun schedule(context: Context, slot: DayTime) {
            try {
                val zone = TimeZone.getDefault()
                val triggerAt = ScheduleClock.nextTrigger(slot, !isStart, System.currentTimeMillis(), zone)
                val date = ScheduleClock.localDate(triggerAt, zone)
                val start = if (!isStart && slot.isOvernight) date.minusDays(1) else date
                val intent = intent(context).putExtra(EXTRA_START_DAY, start.toEpochDay())
                    .putExtra(EXTRA_TRIGGER_AT, triggerAt)
                val operation = PendingIntent.getBroadcast(
                    context, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val manager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
                AlarmDelivery.schedule(manager, triggerAt, operation)
            } catch (e: Exception) {
                AppLogger.log("ALARM", "Could not schedule alarm: ${e.javaClass.simpleName}")
            }
        }

        fun cancel(context: Context) {
            val operation = PendingIntent.getBroadcast(
                context, requestCode, intent(context), PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            ) ?: return
            val manager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            manager.cancel(operation)
        }
    }

    companion object {
        private const val ACTION_ACTIVATE_SCHEDULE = "com.andebugulin.nfcguard.ACTIVATE_SCHEDULE"
        private const val ACTION_DEACTIVATE_SCHEDULE = "com.andebugulin.nfcguard.DEACTIVATE_SCHEDULE"
        private const val EXTRA_SCHEDULE_ID = "schedule_id"
        private const val EXTRA_DAY = "day"
        private const val EXTRA_START_DAY = "start_day"
        private const val EXTRA_TRIGGER_AT = "trigger_at"

        private const val ACTION_CHECK_SCHEDULE = "com.andebugulin.nfcguard.CHECK_SCHEDULE"
        private const val WATCHDOG_INTERVAL_MS = 15L * 60 * 1000  // 15 minutes

        fun scheduleWatchdog(context: Context) {
            if (!StateSyncer.needsMonitoring(AppStateRepository.getInstance(context).current)) return
            val intent = Intent(context, ScheduleAlarmReceiver::class.java).apply {
                action = ACTION_CHECK_SCHEDULE
            }
            val pendingIntent = PendingIntent.getBroadcast(
                context, 99999, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val triggerAt = System.currentTimeMillis() + WATCHDOG_INTERVAL_MS

            AlarmDelivery.schedule(alarmManager, triggerAt, pendingIntent)
            AppLogger.log("ALARM", "Watchdog scheduled for ${java.util.Date(triggerAt)}")
        }

        /**
         * Reconcile overdue focus timers, temporary NFC unlocks and missed
         * schedule transitions in a single repository update. HyperOS and
         * similar drop an app's alarms when they kill it, so the alarms alone
         * are not enough; callers run this whenever the app gets a chance
         * to. Cheap when there is nothing to do: one read of the clock and the
         * current state, no write.
         */
        fun catchUpMissedTransitions(context: Context) {
            val repo = AppStateRepository.getInstance(context)
            val seen = runBlocking { repo.followClock() }

            fun missedEnds(state: AppState, clock: ClockReading): List<String> {
                val zone = TimeZone.getTimeZone(clock.zone)
                val moment = ScheduleClock.momentOf(clock.wall, zone)
                return ScheduleTransitions.missedScheduleEnds(state, moment.day, moment.minuteOfDay, clock.wall, zone)
            }
            fun missedStarts(state: AppState, clock: ClockReading): List<String> {
                val zone = TimeZone.getTimeZone(clock.zone)
                val moment = ScheduleClock.momentOf(clock.wall, zone)
                return ScheduleTransitions.missedScheduleStarts(state, moment.day, moment.minuteOfDay, clock.wall, zone)
            }

            val current = repo.current
            if (current.timedModeDeactivations.values.none { it <= seen.wall } &&
                current.timedModeReactivations.values.none { it <= seen.wall } &&
                missedEnds(current, seen).isEmpty() && missedStarts(current, seen).isEmpty()
            ) return
            try {
                val (ended, started) = runBlocking {
                    repo.updateAt { state, clock ->
                        // Re-check inside the lock: an alarm may have just run, or the
                        // clock may have changed and every deadline with it.
                        val now = clock.wall
                        // Ends first, so a schedule ending and another starting
                        // over the same modes leaves the new one in charge.
                        val endIds = missedEnds(state, clock)
                        val afterEnds = endIds.fold(state) { s, id ->
                            ScheduleTransitions.applyScheduleDeactivation(s, id).newState
                        }
                        val afterTimers = afterEnds.timedModeDeactivations
                            .filterValues { it <= now }.keys.fold(afterEnds) { s, id ->
                                ScheduleTransitions.applyTimedModeDeactivation(s, id).newState
                            }
                        val startIds = missedStarts(afterTimers, clock)
                        val afterStarts = startIds.fold(afterTimers) { s, id ->
                            ScheduleTransitions.applyScheduleActivation(
                                s, id, now, timeZone = TimeZone.getTimeZone(clock.zone)
                            ).newState
                        }
                        // A schedule can cancel a pending resume. Only process
                        // deadlines that survived those changes, under the lock.
                        val next = afterStarts.timedModeReactivations
                            .filterValues { it <= now }.keys.fold(afterStarts) { s, id ->
                                NfcUnlockLogic.applyReactivation(s, id, now).newState
                            }
                        next to (endIds to startIds)
                    }
                }
                if (ended.isNotEmpty()) AppLogger.log("ALARM", "Caught up missed schedule ends: $ended")
                if (started.isNotEmpty()) AppLogger.log("ALARM", "Caught up missed schedule starts: $started")
            } catch (e: Exception) {
                AppLogger.log("ALARM", "Error catching up missed transitions: ${e.message}")
            }
        }

        fun cancelWatchdog(context: Context) {
            val intent = Intent(context, ScheduleAlarmReceiver::class.java).apply {
                action = ACTION_CHECK_SCHEDULE
            }
            val pendingIntent = PendingIntent.getBroadcast(
                context, 99999, intent,
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            pendingIntent?.let {
                val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
                alarmManager.cancel(it)
            }
        }

        private fun alarms(state: AppState, includeDisabledEnds: Boolean = false): Map<CalendarAlarm, DayTime> = buildMap {
            for (schedule in state.schedules) {
                for (slot in schedule.timeSlot.dayTimes) {
                    put(CalendarAlarm(schedule.id, slot.day, isStart = true), slot)
                    if (schedule.hasEndTime || includeDisabledEnds) {
                        put(CalendarAlarm(schedule.id, slot.day, isStart = false), slot)
                    }
                }
            }
        }

        private fun cancel(context: Context, alarms: Set<CalendarAlarm>) {
            for (alarm in alarms) {
                try {
                    alarm.cancel(context)
                } catch (e: Exception) {
                    AppLogger.log("ALARM", "Could not cancel alarm: ${e.javaClass.simpleName}")
                }
            }
        }

        internal fun syncScheduleAlarms(context: Context, old: AppState, new: AppState) {
            val upcoming = alarms(new)
            if (old.schedules != new.schedules) cancel(context, alarms(old).keys - upcoming.keys)
            // Re-arm surviving identities in place. This also restores alarms lost
            // after a reboot or OEM process termination.
            upcoming.forEach { (alarm, slot) -> alarm.schedule(context, slot) }
        }

        fun scheduleAllUpcomingAlarms(context: Context) {
            syncScheduleAlarms(context, AppState(), AppStateRepository.getInstance(context).current)
        }

        fun cancelAllAlarms(context: Context, appState: AppState) {
            cancel(context, alarms(appState, includeDisabledEnds = true).keys)
        }
    }
}
