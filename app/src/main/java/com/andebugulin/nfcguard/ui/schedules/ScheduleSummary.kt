package com.andebugulin.nfcguard.ui.schedules

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.Schedule
import com.andebugulin.nfcguard.SchedulePlan
import com.andebugulin.nfcguard.ScheduleClock
import com.andebugulin.nfcguard.ScheduleClock.endMinuteOfDay
import com.andebugulin.nfcguard.ScheduleClock.startMinuteOfDay
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.TimeZone

/** Day groups preserve individual overrides and ignore unused end times. */
internal data class TimeRange(val start: Int, val end: Int?)

internal fun Schedule.dayGroups() = timeSlot.dayTimes.sortedBy { it.day }.groupBy(
    keySelector = { TimeRange(it.startMinuteOfDay, if (hasEndTime) it.endMinuteOfDay else null) },
    valueTransform = { it.day }
)

internal fun Schedule.nextStart(now: Long, zone: TimeZone = TimeZone.getDefault()): Long? =
    SchedulePlan.nextStart(this, now, zone)

@Composable
internal fun daysLabel(days: List<Int>): String {
    val locale = LocalConfiguration.current.locales[0]
    return when (days) {
        (1..7).toList() -> stringResource(R.string.schedule_every_day)
        (1..5).toList() -> stringResource(R.string.schedule_weekdays)
        listOf(6, 7) -> stringResource(R.string.schedule_weekend)
        else -> days.joinToString(", ") { DayOfWeek.of(it).getDisplayName(TextStyle.SHORT, locale) }
    }
}

@Composable
internal fun timeLabel(range: TimeRange): String {
    val start = ScheduleClock.format(range.start)
    val end = range.end ?: return start
    val finish = ScheduleClock.format(end)
    return if (end <= range.start) stringResource(R.string.schedule_overnight, start, finish)
        else "$start – $finish"
}

@Composable
internal fun transitionLabel(
    schedule: Schedule, active: Boolean, now: Long, skipped: Set<Long> = emptySet(), heldEnd: Long? = null
): String? {
    if (active && !schedule.hasEndTime) return null
    val moment = ScheduleClock.momentOf(now)
    val current = ScheduleClock.occurrenceAt(schedule, moment.day, moment.minuteOfDay)
    val end = if (!active) null
        else heldEnd ?: current?.let { ScheduleClock.nextTrigger(it.slot, end = true, nowMillis = now) }
    val next = end ?: SchedulePlan.nextStart(schedule, now, skipping = skipped) ?: return null
    val zone = ZoneId.systemDefault()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val then = Instant.ofEpochMilli(next).atZone(zone)
    val locale = LocalConfiguration.current.locales[0]
    val date = when (then.toLocalDate()) {
        today -> stringResource(R.string.tg_today)
        today.plusDays(1) -> stringResource(R.string.schedule_tomorrow)
        else -> then.format(DateTimeFormatter.ofPattern(
            android.text.format.DateFormat.getBestDateTimePattern(locale, "EMMMd"), locale
        ))
    }
    val label = if (end != null) R.string.schedule_end else R.string.schedule_next
    return stringResource(label, date, ScheduleClock.format(then.hour * 60 + then.minute))
}
