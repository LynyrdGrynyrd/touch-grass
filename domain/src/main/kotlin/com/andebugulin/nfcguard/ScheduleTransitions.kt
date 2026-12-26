package com.andebugulin.nfcguard

import java.util.TimeZone

/**
 * Pure transformation logic for schedule alarm transitions.
 *
 * Mirrors the structure of [NfcUnlockLogic]: side effects (alarm
 * scheduling, prefs writes, logging) live in [ScheduleAlarmReceiver];
 * everything here is `(state, args) -> state`.
 */
object ScheduleTransitions {

    // ─── Schedule activation ────────────────────────────────────────────────

    sealed class ScheduleActivationResult {
        abstract val newState: AppState

        /** Schedule with the given id does not exist in state. No-op. */
        data class ScheduleNotFound(override val newState: AppState) : ScheduleActivationResult()
        data class Skipped(override val newState: AppState) : ScheduleActivationResult()

        /**
         * Schedule applied. [activatedModeIds] are the modes that actually
         * activated (after conflict and existence filtering).
         * [conflictSkippedModeIds] is purely informational for the caller's
         * log output — those modes were left untouched.
         */
        data class Applied(
            override val newState: AppState,
            val activatedModeIds: Set<String>,
            val conflictSkippedModeIds: Set<String>
        ) : ScheduleActivationResult()
    }

    /**
     * Activate a schedule's linked modes.
     *
     * For each linked mode: skip if mode is missing, skip if it would
     * conflict (BLOCK vs ALLOW) with currently-active modes. Surviving
     * modes are added to activeModes. The schedule itself is marked
     * active and removed from deactivatedSchedules.
     *
     * Activated modes get their `timedModeReactivations` and
     * `pausedModeRemainingMs` entries cleared (the schedule takes over
     * any pending reactivation).
     *
     * Note: the conflict check uses `currentlyActiveModes` as it was at
     * the start — it does NOT re-check after each mode is added. A
     * schedule that links both BLOCK_SELECTED and ALLOW_SELECTED modes
     * applied against an empty active set will produce mixed-polarity
     * state. This is preserved current behavior.
     *
     * [now] is recorded in `scheduleLastStartedAt` so a later
     * [missedScheduleStarts] check knows this occurrence already ran.
     */
    fun applyScheduleActivation(
        state: AppState,
        scheduleId: String,
        now: Long,
        startDay: Long? = null,
        timeZone: TimeZone = TimeZone.getDefault(),
        alarmWeekday: Int? = null
    ): ScheduleActivationResult {
        val schedule = state.schedules.find { it.id == scheduleId }
            ?: return ScheduleActivationResult.ScheduleNotFound(state)

        val skipped = state.skippedScheduleStarts[scheduleId].orEmpty()
        if (skipped.isNotEmpty() || alarmWeekday != null) {
            val moment = ScheduleClock.momentOf(now, timeZone)
            val slot = ScheduleClock.occurrenceAt(schedule, moment.day, moment.minuteOfDay)?.slot
            val today = ScheduleClock.localDate(now, timeZone)
            val date = if (slot != null && slot.day != moment.day) today.minusDays(1) else today
            if ((startDay ?: date.toEpochDay()) in skipped) return ScheduleActivationResult.Skipped(state)
            // In-flight alarms can outlive an edit, a completed window, a time-zone
            // change or an NFC unlock. Only the actual occurrence may start once.
            if (alarmWeekday != null) {
                if (slot == null || slot.day != alarmWeekday || (startDay != null && date.toEpochDay() != startDay))
                    return ScheduleActivationResult.Skipped(state)
                val start = ScheduleClock.onDate(date, slot.startHour * 60 + slot.startMinute, timeZone)
                if (start > now || (state.scheduleLastStartedAt[scheduleId] ?: Long.MIN_VALUE) >= start)
                    return ScheduleActivationResult.Skipped(state)
            }
        }

        val currentlyActive = state.modes.filter { state.activeModes.contains(it.id) }

        val activated = mutableSetOf<String>()
        val conflictSkipped = mutableSetOf<String>()

        schedule.linkedModeIds.forEach { modeId ->
            val mode = state.modes.find { it.id == modeId } ?: return@forEach
            val conflicts = currentlyActive.isNotEmpty() &&
                currentlyActive.any { it.blockMode != mode.blockMode }
            if (conflicts) {
                conflictSkipped.add(modeId)
            } else {
                activated.add(modeId)
            }
        }

        val newState = state.copy(
            activeModes = state.activeModes + activated,
            activeSchedules = state.activeSchedules + scheduleId,
            deactivatedSchedules = state.deactivatedSchedules - scheduleId,
            timedModeReactivations = state.timedModeReactivations - activated,
            pausedModeRemainingMs = state.pausedModeRemainingMs - activated,
            scheduleLastStartedAt = state.scheduleLastStartedAt + (scheduleId to now)
        )

        return ScheduleActivationResult.Applied(newState, activated, conflictSkipped)
    }

    // ─── Missed starts ──────────────────────────────────────────────────────

    /**
     * Schedules that should be running now but whose start never ran.
     *
     * Some OEMs (Xiaomi's HyperOS especially) drop an app's pending alarms
     * when they kill it, so the start alarm can simply never fire. The app
     * calls this whenever it gets a chance to run and applies
     * [applyScheduleActivation] to each result.
     *
     * A schedule counts as missed when [ScheduleClock] says it is running at
     * [day] (1 = Monday) / [minuteOfDay], including the morning half of an
     * overnight schedule, and it has not started since that occurrence began.
     *
     * Already-active schedules are skipped. So is a schedule the user
     * unlocked when there is no start time on record, which is every
     * schedule saved before `scheduleLastStartedAt` existed: there is no way
     * to tell whether that unlock was for the current occurrence.
     */
    fun missedScheduleStarts(
        state: AppState,
        day: Int,
        minuteOfDay: Int,
        now: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): List<String> = state.schedules.filter { schedule ->
        if (schedule.id in state.activeSchedules) return@filter false
        val occurrence = ScheduleClock.occurrenceAt(schedule, day, minuteOfDay)
            ?: return@filter false

        val today = ScheduleClock.localDate(now, timeZone)
        val date = if (occurrence.slot.day == day) today else today.minusDays(1)
        if (date.toEpochDay() in state.skippedScheduleStarts[schedule.id].orEmpty()) return@filter false

        // Resolve the same instant as AlarmManager. Subtracting wall-clock minutes
        // can replay an unlocked overnight schedule when the clocks move back.
        val slot = occurrence.slot
        val start = ScheduleClock.onDate(date, slot.startHour * 60 + slot.startMinute, timeZone)
        if (now < start) return@filter false
        val lastStarted = state.scheduleLastStartedAt[schedule.id]
            ?: return@filter schedule.id !in state.deactivatedSchedules
        lastStarted < start
    }.map { it.id }

    /**
     * Active or temporarily paused schedules whose end alarm should have
     * fired but did not. Apply
     * [applyScheduleDeactivation] to each result.
     *
     * A schedule counts as missed when it has an end time, is not running
     * now, and one of its end times has passed since it last turned on.
     * Measuring from the last start keeps a schedule switched on by hand
     * outside its hours running until its next end, exactly as the end alarm
     * would. Without a start on record nothing is assumed.
     */
    fun missedScheduleEnds(
        state: AppState,
        day: Int,
        minuteOfDay: Int,
        now: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): List<String> = state.schedules.filter { schedule ->
        if (!schedule.hasEndTime) return@filter false
        val paused = schedule.id in state.deactivatedSchedules &&
            schedule.linkedModeIds.any { it in state.timedModeReactivations }
        if (schedule.id !in state.activeSchedules && !paused) return@filter false
        if (ScheduleClock.isRunning(schedule, day, minuteOfDay)) return@filter false
        val lastStarted = state.scheduleLastStartedAt[schedule.id] ?: return@filter false
        schedule.timeSlot.dayTimes.any { slot ->
            ScheduleClock.nextTrigger(slot, end = true, nowMillis = lastStarted, timeZone = timeZone) <= now
        }
    }.map { it.id }

    // ─── Schedule deactivation ──────────────────────────────────────────────

    sealed class ScheduleDeactivationResult {
        abstract val newState: AppState

        data class ScheduleNotFound(override val newState: AppState) : ScheduleDeactivationResult()

        /**
         * Schedule deactivated. [deactivatedModeIds] are the modes
         * actually removed from active; [keptDueToUserTimerModeIds] are
         * the modes that had a user-set timer and were left alive.
         */
        data class Applied(
            override val newState: AppState,
            val deactivatedModeIds: Set<String>,
            val keptDueToUserTimerModeIds: Set<String>
        ) : ScheduleDeactivationResult()
    }

    /**
     * End a schedule. A user-set timer takes priority over the schedule's
     * end time, including when that timer is paused for an NFC break.
     * Otherwise the end also cancels the break's pending reactivation.
     *
     * The schedule itself is removed from both activeSchedules and
     * deactivatedSchedules (the schedule cycle ends cleanly either way).
     */
    fun applyScheduleDeactivation(
        state: AppState,
        scheduleId: String,
        startDay: Long? = null
    ): ScheduleDeactivationResult {
        val schedule = state.schedules.find { it.id == scheduleId }
            ?: return ScheduleDeactivationResult.ScheduleNotFound(state)

        val owned = schedule.linkedModeIds.filter { ScheduleClock.endApplies(state, scheduleId, it, startDay) }
        val (keep, deactivate) = owned.partition {
            it in state.timedModeDeactivations ||
                (it in state.timedModeReactivations && it in state.pausedModeRemainingMs)
        }
        val deactivateSet = deactivate.toSet()
        val keepSet = keep.toSet()

        val newState = state.copy(
            activeModes = state.activeModes - deactivateSet,
            manuallyActivatedModes = state.manuallyActivatedModes - deactivateSet,
            timedModeReactivations = state.timedModeReactivations - deactivateSet,
            pausedModeRemainingMs = state.pausedModeRemainingMs - deactivateSet,
            activeSchedules = state.activeSchedules - scheduleId,
            deactivatedSchedules = state.deactivatedSchedules - scheduleId
        )

        return ScheduleDeactivationResult.Applied(newState, deactivateSet, keepSet)
    }

    // ─── Timed mode deactivation ────────────────────────────────────────────

    sealed class TimedDeactivationResult {
        abstract val newState: AppState

        /** Mode is already inactive — receiver should no-op. */
        data class AlreadyInactive(override val newState: AppState) : TimedDeactivationResult()

        /**
         * Mode deactivated. [deactivatedScheduleIds] are schedules that
         * cascaded off because this was their last active linked mode.
         */
        data class Applied(
            override val newState: AppState,
            val deactivatedScheduleIds: Set<String>
        ) : TimedDeactivationResult()
    }

    /** Only active schedules that lose their last active linked mode end with this stop. */
    internal fun schedulesEndingWith(state: AppState, modeId: String): Set<String> =
        state.schedules.filter { schedule ->
            schedule.id in state.activeSchedules &&
                modeId in schedule.linkedModeIds &&
                schedule.linkedModeIds.none { it != modeId && it in state.activeModes }
        }.mapTo(mutableSetOf()) { it.id }

    /**
     * Deactivate a mode whose user-set timer expired. Cascades to
     * schedules: any active schedule that linked this mode AND whose
     * other linked modes are all already inactive gets marked
     * deactivated.
     */
    fun applyTimedModeDeactivation(
        state: AppState,
        modeId: String
    ): TimedDeactivationResult {
        if (!state.activeModes.contains(modeId)) {
            return TimedDeactivationResult.AlreadyInactive(state)
        }

        val schedulesToDeactivate = schedulesEndingWith(state, modeId)

        val newState = state.copy(
            activeModes = state.activeModes - modeId,
            activeSchedules = state.activeSchedules - schedulesToDeactivate,
            deactivatedSchedules = state.deactivatedSchedules + schedulesToDeactivate,
            manuallyActivatedModes = state.manuallyActivatedModes - modeId,
            timedModeDeactivations = state.timedModeDeactivations - modeId
        )

        return TimedDeactivationResult.Applied(newState, schedulesToDeactivate)
    }
}
