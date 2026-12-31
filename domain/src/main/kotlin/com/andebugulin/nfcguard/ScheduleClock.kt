package com.andebugulin.nfcguard

import java.time.Instant
import java.time.LocalDate
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * The one place that knows how schedule times map onto real time.
 *
 * Schedule days are 1 = Monday .. 7 = Sunday. A [DayTime] whose end is not
 * after its start is overnight: it ends on the following day, so
 * `22:00 - 07:00` runs into the next morning and `09:00 - 00:00` ends at
 * midnight. Everything that asks "is this schedule running now?", "until
 * when?" or "when does its next alarm fire?" goes through here, so the
 * overnight rule lives in exactly one place.
 */
object ScheduleClock {

    const val MINUTES_PER_DAY = 24 * 60

    /** Schedule day (1 = Monday .. 7 = Sunday) for a `Calendar.DAY_OF_WEEK`. */
    fun dayOf(calendarDayOfWeek: Int): Int = when (calendarDayOfWeek) {
        Calendar.MONDAY -> 1
        Calendar.TUESDAY -> 2
        Calendar.WEDNESDAY -> 3
        Calendar.THURSDAY -> 4
        Calendar.FRIDAY -> 5
        Calendar.SATURDAY -> 6
        else -> 7
    }

    /** A point in time as schedules see it. */
    data class Moment(val day: Int, val minuteOfDay: Int, val epochDay: Long? = null)

    fun momentOf(millis: Long, timeZone: TimeZone = TimeZone.getDefault()): Moment {
        val local = Instant.ofEpochMilli(millis).atZone(timeZone.toZoneId())
        return Moment(local.dayOfWeek.value, local.hour * 60 + local.minute, local.toLocalDate().toEpochDay())
    }

    fun previousDay(day: Int): Int = if (day == 1) 7 else day - 1

    val DayTime.startMinuteOfDay: Int get() = startHour * 60 + startMinute
    val DayTime.endMinuteOfDay: Int get() = endHour * 60 + endMinute

    /** Ends on the following day. Only meaningful for schedules with an end time. */
    val DayTime.isOvernight: Boolean get() = endMinuteOfDay <= startMinuteOfDay

    /**
     * The occurrence of a schedule running at a moment: its time slot and how
     * many minutes ago it started (always at least 0).
     */
    data class Occurrence(val slot: DayTime, val minutesSinceStart: Int)

    /**
     * The occurrence of [schedule] running on schedule day [day] at
     * [minuteOfDay], or null when it is not running. Without an end time a
     * schedule runs from its start until midnight, as far as the clock is
     * concerned (it stays on until the user turns it off).
     */
    fun occurrenceAt(schedule: Schedule, day: Int, minuteOfDay: Int): Occurrence? {
        schedule.timeSlot.getTimeForDay(day)?.let { today ->
            val start = today.startMinuteOfDay
            if (minuteOfDay >= start) {
                val running = !schedule.hasEndTime || today.isOvernight ||
                    minuteOfDay < today.endMinuteOfDay
                if (running) return Occurrence(today, minuteOfDay - start)
            }
        }
        if (!schedule.hasEndTime) return null
        val yesterday = schedule.timeSlot.getTimeForDay(previousDay(day)) ?: return null
        if (yesterday.isOvernight && minuteOfDay < yesterday.endMinuteOfDay) {
            return Occurrence(yesterday, minuteOfDay + MINUTES_PER_DAY - yesterday.startMinuteOfDay)
        }
        return null
    }

    fun isRunning(schedule: Schedule, day: Int, minuteOfDay: Int): Boolean =
        occurrenceAt(schedule, day, minuteOfDay) != null

    /** Also true for a session that a clock change has moved outside its hours. */
    fun isRunning(state: AppState, schedule: Schedule, day: Int, minuteOfDay: Int): Boolean =
        (schedule.id in state.heldScheduleEnds && ScheduleTransitions.isOn(state, schedule)) ||
            isRunning(schedule, day, minuteOfDay)

    /**
     * End of the occurrence running now as minute of day, or null when the
     * schedule is not running or has no end time. Used for "UNTIL hh:mm".
     */
    fun runningEndMinute(schedule: Schedule, day: Int, minuteOfDay: Int): Int? {
        if (!schedule.hasEndTime) return null
        return occurrenceAt(schedule, day, minuteOfDay)?.slot?.endMinuteOfDay
    }

    /**
     * When the schedules holding [modeId] on will let it go, as minute of
     * day, or null when no running schedule with an end time links it. The
     * first end alarm deactivates the mode, so with several running
     * schedules the soonest end wins, counted across midnight.
     */
    fun modeHeldUntil(
        state: AppState, modeId: String, moment: Moment, timeZone: TimeZone = TimeZone.getDefault()
    ): Int? =
        state.schedules
            .filter { modeId in it.linkedModeIds }
            .mapNotNull { schedule ->
                if (!schedule.hasEndTime) return@mapNotNull null
                if (!isRunning(state, schedule, moment.day, moment.minuteOfDay)) return@mapNotNull null
                heldEnd(state, schedule.id)?.let { return@mapNotNull momentOf(it, timeZone).minuteOfDay }
                val slot = occurrenceAt(schedule, moment.day, moment.minuteOfDay)?.slot ?: return@mapNotNull null
                val startDay = moment.epochDay?.let { if (slot.day == moment.day) it else it - 1 }
                slot.endMinuteOfDay.takeIf { endApplies(state, schedule.id, modeId, startDay) }
            }
            .minByOrNull { (it - moment.minuteOfDay + MINUTES_PER_DAY) % MINUTES_PER_DAY }

    /**
     * The end of a session held through a clock change, for display. The exact
     * end can fall a few milliseconds short of the minute people expect.
     */
    fun heldEnd(state: AppState, scheduleId: String): Long? =
        state.heldScheduleEnds[scheduleId]?.let { (it + 30_000).floorDiv(60_000L) * 60_000 }

    /** A skipped start cannot claim a mode running under another schedule. */
    internal fun endApplies(state: AppState, scheduleId: String, modeId: String, startDay: Long?): Boolean =
        startDay == null || startDay !in state.skippedScheduleStarts[scheduleId].orEmpty() ||
            scheduleId in state.activeSchedules || modeId in state.manuallyActivatedModes ||
            (scheduleId in state.deactivatedSchedules && modeId in state.timedModeReactivations)

    /**
     * True when an end alarm of [schedule] is still ahead today: it is
     * running now, or today's slot has not started yet.
     */
    fun hasEndAhead(schedule: Schedule, moment: Moment): Boolean {
        if (!schedule.hasEndTime) return false
        if (isRunning(schedule, moment.day, moment.minuteOfDay)) return true
        val today = schedule.timeSlot.getTimeForDay(moment.day) ?: return false
        return moment.minuteOfDay < today.startMinuteOfDay
    }

    /**
     * Next moment strictly after [nowMillis] at which [slot]'s start (or end,
     * when [end] is true) falls, in [timeZone]. An overnight end falls on the
     * day after the slot's own day.
     */
    fun nextTrigger(
        slot: DayTime,
        end: Boolean,
        nowMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long {
        val minute = if (end) slot.endMinuteOfDay else slot.startMinuteOfDay
        val dayOffset = if (end && slot.isOvernight) 1 else 0
        require(slot.day in 1..7)
        val today = localDate(nowMillis, timeZone)
        val days = Math.floorMod(slot.day + dayOffset - today.dayOfWeek.value, 7)
        val date = today.plusDays(days.toLong())
        val candidate = onDate(date, minute, timeZone)
        return if (candidate > nowMillis) candidate else onDate(date.plusWeeks(1), minute, timeZone)
    }

    fun localDate(millis: Long, zone: TimeZone): LocalDate =
        Instant.ofEpochMilli(millis).atZone(zone.toZoneId()).toLocalDate()

    // Resolve on the target date. Setting 02:30 on a spring-forward Sunday
    // before advancing to Monday would otherwise silently move Monday to 03:30.
    // Match Calendar's later offset when a clock moves back.
    internal fun onDate(date: LocalDate, minute: Int, zone: TimeZone): Long =
        date.atStartOfDay().plusMinutes(minute.toLong()).atZone(zone.toZoneId())
            .withLaterOffsetAtOverlap().toInstant().toEpochMilli()

    /** "hh:mm" for a minute of day; 24:00 is shown as 00:00. */
    fun format(minuteOfDay: Int): String {
        val m = minuteOfDay % MINUTES_PER_DAY
        return String.format(Locale.ROOT, "%02d:%02d", m / 60, m % 60)
    }
}
