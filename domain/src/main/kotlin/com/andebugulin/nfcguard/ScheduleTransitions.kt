package com.andebugulin.nfcguard

import com.andebugulin.nfcguard.ScheduleClock.endMinuteOfDay
import com.andebugulin.nfcguard.ScheduleClock.isOvernight
import com.andebugulin.nfcguard.ScheduleClock.startMinuteOfDay
import java.time.LocalDate
import java.util.TimeZone

/**
 * Pure transformation logic for schedule alarm transitions.
 *
 * Mirrors the structure of [NfcUnlockLogic]: side effects (alarm
 * scheduling, prefs writes, logging) live in [ScheduleAlarmReceiver];
 * everything here is `(state, args) -> state`.
 */
object ScheduleTransitions {

    internal data class DatedOccurrence(
        val date: LocalDate, val slot: DayTime, val startsAt: Long,
        /** Midnight when the schedule has no end time, as in [ScheduleClock.occurrenceAt]. */
        val endsAt: Long
    )

    // An overnight window belongs to the date it started. Resolve the same instant
    // as AlarmManager, including the later offset in a repeated hour.
    private fun datedOccurrence(
        schedule: Schedule, day: Int, minuteOfDay: Int, now: Long, zone: TimeZone
    ): DatedOccurrence? {
        val slot = ScheduleClock.occurrenceAt(schedule, day, minuteOfDay)?.slot ?: return null
        val today = ScheduleClock.localDate(now, zone)
        val date = if (slot.day == day) today else today.minusDays(1)
        val endsAt = when {
            !schedule.hasEndTime -> ScheduleClock.onDate(date.plusDays(1), 0, zone)
            slot.isOvernight -> ScheduleClock.onDate(date.plusDays(1), slot.endMinuteOfDay, zone)
            else -> ScheduleClock.onDate(date, slot.endMinuteOfDay, zone)
        }
        return DatedOccurrence(date, slot, ScheduleClock.onDate(date, slot.startMinuteOfDay, zone), endsAt)
    }

    internal fun occurrenceAt(schedule: Schedule, at: Long, zone: TimeZone): DatedOccurrence? {
        val moment = ScheduleClock.momentOf(at, zone)
        return datedOccurrence(schedule, moment.day, moment.minuteOfDay, at, zone)
    }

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
     *
     * An end held through a clock change stands when it is later than the end
     * of the occurrence starting now. A start never shortens a session.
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
            val current = datedOccurrence(schedule, moment.day, moment.minuteOfDay, now, timeZone)
            val date = startDay ?: current?.date?.toEpochDay() ?: moment.epochDay
            if (date != null && date in skipped) return ScheduleActivationResult.Skipped(state)
            // In-flight alarms can outlive an edit, a completed window, a time-zone
            // change or an NFC unlock. Only the actual occurrence may start once.
            if (alarmWeekday != null) {
                if (current == null || current.date.dayOfWeek.value != alarmWeekday ||
                    date != current.date.toEpochDay() || current.startsAt > now ||
                    (state.scheduleLastStartedAt[scheduleId] ?: Long.MIN_VALUE) >= current.startsAt
                ) return ScheduleActivationResult.Skipped(state)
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
            scheduleLastStartedAt = state.scheduleLastStartedAt + (scheduleId to now),
            heldScheduleEnds = state.heldScheduleEnds.filter { (id, end) ->
                id != scheduleId || end > (occurrenceAt(schedule, now, timeZone)?.endsAt ?: now)
            }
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
     * Already-active schedules are skipped, unless a clock change has moved them
     * into an occurrence that has not started. So is a schedule the user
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
        if (schedule.id in state.activeSchedules && schedule.id !in state.heldScheduleEnds) return@filter false
        val current = datedOccurrence(schedule, day, minuteOfDay, now, timeZone) ?: return@filter false
        if (current.date.toEpochDay() in state.skippedScheduleStarts[schedule.id].orEmpty()) return@filter false
        if (now < current.startsAt) return@filter false
        val lastStarted = state.scheduleLastStartedAt[schedule.id]
            ?: return@filter schedule.id !in state.deactivatedSchedules
        lastStarted < current.startsAt
    }.map { it.id }

    /**
     * Active or temporarily paused schedules whose end alarm should have
     * fired but did not. Apply
     * [applyScheduleDeactivation] to each result.
     *
     * An old session can still be active inside the next weekly window.
     * End that session before checking whether the new start is due or skipped.
     * Measuring from the last start keeps a schedule switched on by hand
     * outside its hours running until its next end, exactly as the end alarm
     * would. Without a start on record nothing is assumed.
     * After a clock change only the held end counts.
     */
    fun missedScheduleEnds(
        state: AppState,
        day: Int,
        minuteOfDay: Int,
        now: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): List<String> = state.schedules.filter { schedule ->
        val end = state.heldScheduleEnds[schedule.id]
            ?: if (schedule.hasEndTime && isOn(state, schedule)) {
                val current = datedOccurrence(schedule, day, minuteOfDay, now, timeZone)
                sessionEnd(schedule, state.scheduleLastStartedAt[schedule.id], current, now, timeZone)
            } else null
        end != null && end <= now
    }.map { it.id }

    /** Active, or paused by a break that will resume it. */
    internal fun isOn(state: AppState, schedule: Schedule): Boolean =
        schedule.id in state.activeSchedules || (schedule.id in state.deactivatedSchedules &&
            schedule.linkedModeIds.any { it in state.timedModeReactivations })

    private fun sessionEnd(
        schedule: Schedule, lastStarted: Long?, current: DatedOccurrence?, now: Long, timeZone: TimeZone
    ): Long? =
        if (current != null && (lastStarted == null || lastStarted >= current.startsAt)) current.endsAt
        else schedule.timeSlot.dayTimes.minOfOrNull { slot ->
            ScheduleClock.nextTrigger(slot, end = true, nowMillis = lastStarted ?: now, timeZone = timeZone)
        }

    /** Whether an end of [schedule] has anything to stop: its own session, or a mode it links. */
    fun canEnd(state: AppState, schedule: Schedule): Boolean = schedule.hasEndTime &&
        (schedule.id in state.activeSchedules || schedule.linkedModeIds.any {
            it in state.activeModes || it in state.timedModeReactivations
        })

    /** When [schedule] will next stop something, or null when it has nothing to stop. */
    internal fun nextEnd(state: AppState, schedule: Schedule, now: Long, timeZone: TimeZone): Long? {
        if (!canEnd(state, schedule)) return null
        state.heldScheduleEnds[schedule.id]?.let { return it }
        if (isOn(state, schedule)) return sessionEnd(schedule, state.scheduleLastStartedAt[schedule.id],
            occurrenceAt(schedule, now, timeZone), now, timeZone)
        // The end alarm also stops a linked mode that was started by hand.
        return schedule.timeSlot.dayTimes.mapNotNull { slot ->
            val end = ScheduleClock.nextTrigger(slot, end = true, nowMillis = now, timeZone = timeZone)
            val date = ScheduleClock.localDate(end, timeZone).minusDays(if (slot.isOvernight) 1 else 0)
            end.takeIf {
                schedule.linkedModeIds.any { ScheduleClock.endApplies(state, schedule.id, it, date.toEpochDay()) }
            }
        }.minOrNull()
    }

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

        // A queued end may belong to a weekday that was removed from this schedule.
        if (startDay != null) {
            val weekday = LocalDate.ofEpochDay(startDay).dayOfWeek.value
            if (!schedule.hasEndTime || schedule.timeSlot.getTimeForDay(weekday) == null) {
                return ScheduleDeactivationResult.Applied(state, emptySet(), emptySet())
            }
        }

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
            deactivatedSchedules = state.deactivatedSchedules - scheduleId,
            heldScheduleEnds = state.heldScheduleEnds - scheduleId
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
