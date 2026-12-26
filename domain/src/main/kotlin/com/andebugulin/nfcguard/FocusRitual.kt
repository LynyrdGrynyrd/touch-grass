package com.andebugulin.nfcguard

import java.util.TimeZone

/** One shared time across the selected days. The full schedule editor can add exceptions later. */
data class RitualWindow(val days: Set<Int>, val start: Int, val end: Int) {
    val valid: Boolean get() = days.isNotEmpty() && days.all { it in 1..7 } &&
        start in 0 until ScheduleClock.MINUTES_PER_DAY &&
        end in 0 until ScheduleClock.MINUTES_PER_DAY && start != end

    fun timeSlot() = TimeSlot(days.sorted().map { day ->
        DayTime(day, start / 60, start % 60, end / 60, end % 60)
    })
}

/** A ritual becomes an ordinary block-list mode and, optionally, one linked schedule. */
data class FocusRitual(
    val name: String,
    val intention: String,
    val apps: List<String>,
    val window: RitualWindow? = null
) {
    fun nameTaken(state: AppState): Boolean =
        state.modes.any { it.name.trim().equals(name.trim(), ignoreCase = true) } ||
            (window != null && state.schedules.any { it.name.trim().equals(name.trim(), ignoreCase = true) })

    /** Revalidate the entire draft against the current state inside the repository's single write. */
    fun addTo(
        state: AppState, modeId: String, scheduleId: String, now: Long, zone: TimeZone = TimeZone.getDefault()
    ): AppState? {
        val title = name.trim()
        if (title.isBlank() || title.length > 30 || nameTaken(state) ||
            modeId.isBlank() || state.modes.any { it.id == modeId } || modeId in state.activeModes ||
            modeId in state.timedModeReactivations || state.schedules.any { modeId in it.linkedModeIds } ||
            apps.isEmpty() || apps.any { it.isBlank() || it in BlockDecider.CRITICAL_SYSTEM_APPS }) return null

        val mode = Mode(modeId, title, apps.distinct(), nfcTagIds = listOf("ANY"),
            intention = Mode.intentionDraft(intention).trim())
        val modes = state.modes + mode
        if (window == null) return state.copy(modes = modes)
        if (!window.valid || scheduleId.isBlank() || state.schedules.any { it.id == scheduleId } ||
            scheduleId in state.activeSchedules) return null

        val schedule = Schedule(scheduleId, title, window.timeSlot(), listOf(mode.id), hasEndTime = true)
        val moment = ScheduleClock.momentOf(now, zone)
        // Creating a ritual partway through its window must not look like a missed
        // alarm to the watchdog or during boot. Only skip this one occurrence.
        val starts = if (ScheduleClock.isRunning(schedule, moment.day, moment.minuteOfDay))
            state.scheduleLastStartedAt + (scheduleId to now) else state.scheduleLastStartedAt
        return state.copy(modes = modes, schedules = state.schedules + schedule, scheduleLastStartedAt = starts)
    }
}
