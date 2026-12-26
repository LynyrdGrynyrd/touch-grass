package com.andebugulin.nfcguard.ui.schedules

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.Schedule
import com.andebugulin.nfcguard.ScheduleClock
import com.andebugulin.nfcguard.SchedulePlan
import com.andebugulin.nfcguard.SchedulePlan.Window
import com.andebugulin.nfcguard.ui.GrassPalette.Amber
import com.andebugulin.nfcguard.ui.GrassPalette.Cream
import com.andebugulin.nfcguard.ui.GrassPalette.Fog
import com.andebugulin.nfcguard.ui.GrassPalette.Lime
import com.andebugulin.nfcguard.ui.GrassPalette.Moss
import com.andebugulin.nfcguard.ui.GrassPalette.Night
import com.andebugulin.nfcguard.ui.GrassPalette.Panel
import com.andebugulin.nfcguard.ui.components.ScreenHeader
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.TimeZone

@Composable
internal fun WeekAheadLink(state: AppState, now: Long, onClick: () -> Unit) {
    val overlap = remember(state, now) {
        val week = SchedulePlan.week(state, now)
        week.any { window -> week.any(window::overlaps) }
    }
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("schedule:week"),
        shape = RoundedCornerShape(20.dp), color = Moss, onClick = onClick
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Default.DateRange, null, tint = Lime)
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.plan_week), color = Cream, fontSize = 18.sp,
                    fontWeight = FontWeight.Bold)
                Text(stringResource(if (overlap) R.string.plan_week_check else R.string.plan_week_hint),
                    color = if (overlap) Amber else Fog, fontSize = 14.sp, lineHeight = 19.sp)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Lime)
        }
    }
}

@Composable
internal fun startDescription(time: Long): String {
    val locale = LocalConfiguration.current.locales[0]
    val local = Instant.ofEpochMilli(time).atZone(TimeZone.getDefault().toZoneId())
    val pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, "EMMMd")
    return stringResource(R.string.plan_review_date, local.format(DateTimeFormatter.ofPattern(pattern, locale)),
        ScheduleClock.format(local.hour * 60 + local.minute))
}

@Composable
internal fun WeekAheadScreen(state: AppState, now: Long, onBack: () -> Unit) {
    val zone = TimeZone.getDefault()
    val locale = LocalConfiguration.current.locales[0]
    val windows = remember(state, now, zone) { SchedulePlan.week(state, now, zone) }
    val pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, "EEEEMMMd")
    val formatter = remember(locale) { DateTimeFormatter.ofPattern(pattern, locale) }
    val today = ScheduleClock.localDate(now, zone)
    val groups = windows.groupBy { ScheduleClock.localDate(it.start, zone) }
    Box(Modifier.fillMaxSize().background(Night).windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxSize()) {
            ScreenHeader(stringResource(R.string.plan_week), onBack)
            LazyColumn(contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    Text(if (windows.isEmpty()) stringResource(R.string.plan_empty)
                        else stringResource(R.string.plan_intro),
                        color = Fog, fontSize = 14.sp, lineHeight = 20.sp)
                }
                groups.forEach { (date, day) ->
                    item {
                        val title = when (date) {
                            today -> stringResource(R.string.tg_today)
                            today.plusDays(1) -> stringResource(R.string.schedule_tomorrow)
                            else -> formatter.format(date)
                        }
                        Text(title, modifier = Modifier.padding(top = 6.dp).semantics { heading() },
                            fontWeight = FontWeight.Bold, color = Cream, fontSize = 22.sp)
                    }
                    items(day.size) { i ->
                        val window = day[i]
                        val schedule = window.schedule
                        val modes = state.modes.filter { it.id in schedule.linkedModeIds }
                        val start = ScheduleClock.momentOf(window.start, zone).minuteOfDay
                        val end = window.end
                        val hours = if (end == null) stringResource(R.string.plan_no_end,
                            ScheduleClock.format(start)) else {
                            val finish = ScheduleClock.format(ScheduleClock.momentOf(end, zone).minuteOfDay)
                            if (ScheduleClock.localDate(end, zone) != date)
                                stringResource(R.string.schedule_overnight, ScheduleClock.format(start), finish)
                            else "${ScheduleClock.format(start)} – $finish"
                        }
                        Surface(Modifier.fillMaxWidth(), color = Panel, shape = RoundedCornerShape(20.dp)) {
                            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                val accent = if (window.skipped) Amber else Lime
                                Row(verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Box(Modifier.size(8.dp).background(accent, CircleShape))
                                    Text(if (window.skipped) stringResource(R.string.plan_skipped, hours)
                                        else hours, color = accent, fontSize = 16.sp,
                                        fontWeight = FontWeight.SemiBold, lineHeight = 21.sp)
                                }
                                Text(schedule.name, color = Cream, fontSize = 20.sp, lineHeight = 25.sp,
                                    fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
                                Text(modes.joinToString(", ") { it.name }, color = Fog, lineHeight = 21.sp)
                                if (window.start <= now) Text(stringResource(R.string.plan_now), color = Lime)
                                OverlapNotice(schedule, windows.filter(window::overlaps), state)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Show a single actionable warning both in the draft editor and for a specific upcoming window. */
@Composable
internal fun OverlapNotice(schedule: Schedule, overlaps: List<Window>, state: AppState) {
    if (overlaps.isEmpty()) return
    val names = overlaps.map { it.schedule.name }.distinct().joinToString(", ")
    val linked = overlaps.flatMap { it.schedule.linkedModeIds }.toSet()
    val conflicts = state.modes.filter { it.id in linked || it.id in schedule.linkedModeIds }
        .map { it.blockMode }.distinct().size > 1
    val possible = !schedule.hasEndTime || overlaps.any { it.end == null }
    val note = when {
        conflicts -> R.string.plan_conflict
        schedule.linkedModeIds.any { it in linked } -> R.string.plan_shared
        else -> null
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
            .background(Amber.copy(alpha = .09f), RoundedCornerShape(14.dp)).padding(12.dp)
            .semantics(mergeDescendants = true) {}) {
        Icon(Icons.Default.Info, null, Modifier.size(18.dp), tint = Amber)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(if (possible) R.string.plan_possible else R.string.plan_overlap, names),
                color = Amber, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 19.sp)
            if (note != null) Text(stringResource(note), color = Cream, fontSize = 14.sp, lineHeight = 19.sp)
        }
    }
}
