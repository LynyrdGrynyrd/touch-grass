package com.andebugulin.nfcguard

import com.andebugulin.nfcguard.ScheduleClock.endMinuteOfDay
import com.andebugulin.nfcguard.ScheduleClock.isOvernight
import com.andebugulin.nfcguard.ScheduleClock.startMinuteOfDay
import java.time.Instant
import java.util.TimeZone

/** A date-specific plan. Never put exceptions on the weekly template or in a backup. */
object SchedulePlan {
    data class Window(
        val schedule: Schedule,
        val start: Long,
        val end: Long?,
        val skipped: Boolean
    ) {
        /** Open-ended schedules could still be active. Never imply a midnight release. */
        fun overlaps(other: Window): Boolean =
            !skipped && !other.skipped && schedule.id != other.schedule.id &&
                (end == null || other.start < end) && (other.end == null || start < other.end)
    }

    fun nextStart(
        schedule: Schedule,
        after: Long,
        zone: TimeZone = TimeZone.getDefault(),
        skipping: Set<Long> = emptySet()
    ): Long? = schedule.timeSlot.dayTimes.minOfOrNull { slot ->
        var time = ScheduleClock.nextTrigger(slot, false, after, zone)
        while (skipping.isNotEmpty() && ScheduleClock.localDate(time, zone).toEpochDay() in skipping) {
            time = ScheduleClock.nextTrigger(slot, false, time, zone)
        }
        time
    }

    /** Recheck a reviewed date under the repository lock. Never roll a stale confirmation into next week. */
    fun changeNextStart(
        state: AppState, reviewed: Schedule, start: Long, skip: Boolean,
        now: Long, zone: TimeZone = TimeZone.getDefault()
    ): AppState? {
        if (state.schedules.find { it.id == reviewed.id } != reviewed ||
            nextStart(reviewed, now, zone) != start) return null
        val dates = state.skippedScheduleStarts[reviewed.id].orEmpty()
        val date = ScheduleClock.localDate(start, zone).toEpochDay()
        if ((date in dates) == skip) return null
        // A skipped overnight start must remain suppressed after midnight, even
        // if the user is already planning tomorrow. Keep the set bounded.
        val today = ScheduleClock.localDate(now, zone).toEpochDay()
        val keep = dates.filterTo(mutableSetOf()) { it in (today - 1)..(today + 7) }
        if (skip) keep.add(date) else keep.remove(date)
        val updated = if (keep.isEmpty()) state.skippedScheduleStarts - reviewed.id
            else state.skippedScheduleStarts + (reviewed.id to keep)
        return state.copy(skippedScheduleStarts = updated)
    }

    /**
     * A new or moved start inside an open window was never missed. Mark it handled,
     * just like a newly saved focus ritual. Never disturb an active or paused end.
     * Retain one-off exceptions only for the same local start on the same weekday.
     * A changed schedule merged from another configuration is a new plan.
     */
    fun withSchedules(
        state: AppState, schedules: List<Schedule>, now: Long,
        zone: TimeZone = TimeZone.getDefault(), importing: Boolean = false
    ): AppState {
        val old = state.schedules.associateBy { it.id }
        val skipped = state.skippedScheduleStarts.toMutableMap()
        val handled = state.scheduleLastStartedAt.toMutableMap()
        val held = state.heldScheduleEnds.toMutableMap()
        val moment = ScheduleClock.momentOf(now, zone)
        for (schedule in schedules) {
            val id = schedule.id
            val previous = old[id]
            if (previous == schedule) continue
            // New hours replace an end held from the old ones.
            if (previous?.timeSlot != schedule.timeSlot) held.remove(id)
            val dates = skipped.remove(id)
            if (dates != null && previous != null && !importing) {
                val keep = dates.filterTo(mutableSetOf()) {
                    val day = java.time.LocalDate.ofEpochDay(it).dayOfWeek.value
                    val before = previous.timeSlot.getTimeForDay(day)
                    before != null && before.startMinuteOfDay == schedule.timeSlot.getTimeForDay(day)?.startMinuteOfDay
                }
                if (keep.isNotEmpty()) skipped[id] = keep
            }
            val suspended = id in state.deactivatedSchedules &&
                schedule.linkedModeIds.any { it in state.timedModeReactivations }
            if (id !in state.activeSchedules && !suspended &&
                ScheduleClock.isRunning(schedule, moment.day, moment.minuteOfDay)) handled[id] = now
        }
        return state.copy(schedules = schedules, scheduleLastStartedAt = handled, skippedScheduleStarts = skipped,
            heldScheduleEnds = held)
    }

    /** Next seven local days, including windows still active from before the preview. */
    fun week(state: AppState, now: Long, zone: TimeZone = TimeZone.getDefault()): List<Window> {
        val localNow = Instant.ofEpochMilli(now).atZone(zone.toZoneId())
        val today = localNow.toLocalDate()
        val horizon = localNow.plusWeeks(1).toInstant().toEpochMilli()
        val windows = mutableListOf<Window>()
        for (schedule in state.schedules) {
            val dates = state.skippedScheduleStarts[schedule.id].orEmpty()
            val active = schedule.id in state.activeSchedules && schedule.id !in state.deactivatedSchedules
            val linked = state.modes.any { it.id in schedule.linkedModeIds }
            if (!linked) continue
            val held = ScheduleClock.heldEnd(state, schedule.id)?.takeIf { active }
            if (active && (!schedule.hasEndTime || held != null)) {
                state.scheduleLastStartedAt[schedule.id]?.takeIf { it <= now }?.let {
                    windows += Window(schedule, it, held, skipped = false)
                }
            }
            for (offset in -1L..7L) {
                val date = today.plusDays(offset)
                val slot = schedule.timeSlot.getTimeForDay(date.dayOfWeek.value) ?: continue
                val start = ScheduleClock.onDate(date, slot.startMinuteOfDay, zone)
                if (start >= horizon) continue
                val end = if (schedule.hasEndTime) ScheduleClock.onDate(
                    if (slot.isOvernight) date.plusDays(1) else date, slot.endMinuteOfDay, zone
                ) else null
                if (start <= now && (!active || held != null || end == null || end <= now)) continue
                windows += Window(schedule, start, end, start > now && date.toEpochDay() in dates)
            }
        }
        return windows.sortedBy { it.start }
    }
}
