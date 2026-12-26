package com.andebugulin.nfcguard.ui.stats

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.andebugulin.nfcguard.AppTrend
import com.andebugulin.nfcguard.Change
import com.andebugulin.nfcguard.DayStats
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.StatsLog
import com.andebugulin.nfcguard.StatsLogic
import com.andebugulin.nfcguard.StatsSummary
import com.andebugulin.nfcguard.reflection
import com.andebugulin.nfcguard.data.InstalledApps
import com.andebugulin.nfcguard.ui.GrassPalette.Amber
import com.andebugulin.nfcguard.ui.GrassPalette.Coral
import com.andebugulin.nfcguard.ui.GrassPalette.Cream
import com.andebugulin.nfcguard.ui.GrassPalette.Fog
import com.andebugulin.nfcguard.ui.GrassPalette.Lime
import com.andebugulin.nfcguard.ui.GrassPalette.Line
import com.andebugulin.nfcguard.ui.GrassPalette.Moss
import com.andebugulin.nfcguard.ui.GrassPalette.Muted
import com.andebugulin.nfcguard.ui.GrassPalette.Night
import com.andebugulin.nfcguard.ui.GrassPalette.Panel
import com.andebugulin.nfcguard.ui.GuardianViewModel
import com.andebugulin.nfcguard.ui.components.ScreenHeader
import com.andebugulin.nfcguard.ui.puck.PuckLandscape
import com.andebugulin.nfcguard.ui.visibleClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle

private const val TOP_APP_LIMIT = 3
internal val DayStats.total: Int get() = attemptCount + nfcUnlocks + recoveries

@Composable
fun StatsScreen(viewModel: GuardianViewModel, onBack: () -> Unit) {
    val log by viewModel.statsLog.collectAsStateWithLifecycle()
    val now by visibleClock()
    val today = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate()
    StatsDashboard(log, today, onBack)
}

@Composable
internal fun StatsDashboard(log: StatsLog, today: LocalDate, onBack: () -> Unit) {
    // A clock adjustment can leave future records in the log. Never include those
    // in an earlier week's total, even though the date cells would be disabled.
    val summary = remember(log, today) {
        val cutoff = today.toString()
        StatsLogic.summarize(StatsLog(log.days.filterKeys { it <= cutoff }), today)
    }
    val peak = (summary.thisWeek + summary.lastWeek).maxOf { it.total }
    val monday = today.minusDays(summary.todayIndex.toLong())
    var selectedDay by rememberSaveable(today) { mutableLongStateOf(today.toEpochDay()) }
    val selected = LocalDate.ofEpochDay(selectedDay).takeIf { it in monday.minusWeeks(1)..today } ?: today
    val previous = selected < monday
    val start = if (previous) monday.minusWeeks(1) else monday
    val week = if (previous) summary.lastWeek else summary.thisWeek
    val selectedIndex = selected.dayOfWeek.value - 1
    val locale = LocalConfiguration.current.locales[0]
    val monthDay = remember(locale) {
        DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(locale, "MMMd"), locale)
    }

    Column(Modifier.fillMaxSize().background(Night).windowInsetsPadding(WindowInsets.systemBars),
        horizontalAlignment = Alignment.CenterHorizontally) {
        ScreenHeader(title = stringResource(R.string.stats_title), onBack = onBack, modifier = Modifier.widthIn(max = 560.dp))
        Column(
            Modifier.widthIn(max = 560.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (peak == 0) {
                Surface(shape = RoundedCornerShape(28.dp), color = Panel, modifier = Modifier.fillMaxWidth()) {
                    Column {
                        Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(stringResource(R.string.stats_empty_title), fontSize = 26.sp, lineHeight = 32.sp,
                                fontWeight = FontWeight.Bold, color = Cream, modifier = Modifier.semantics { heading() })
                            Text(stringResource(R.string.stats_empty_body), color = Fog)
                        }
                        PuckLandscape(daylight = false, completedSessions = log.completedPuckSessions)
                    }
                }
            } else {
                StatsPanel {
                    WeekSelector(previous) { showPrevious ->
                        if (showPrevious != previous) {
                            // Keep the weekday for easy comparisons. Future days cannot be selected.
                            val weekStart = if (showPrevious) monday.minusWeeks(1) else monday
                            selectedDay = minOf(today, weekStart.plusDays(selectedIndex.toLong())).toEpochDay()
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                    val end = if (previous) start.plusDays(6) else today
                    Text(stringResource(R.string.stats_date_range, start.format(monthDay), end.format(monthDay)),
                        fontWeight = FontWeight.Medium, color = Fog, fontSize = 14.sp)
                    Headline(summary, previous)
                    Spacer(Modifier.height(14.dp))
                    if (week.none { it.total > 0 }) {
                        Text(stringResource(R.string.stats_empty_week), color = Fog)
                    }
                    WeekBars(week, peak, if (previous) null else summary.todayIndex, start, selected) {
                        selectedDay = it.toEpochDay()
                    }
                    Spacer(Modifier.height(14.dp))
                    Legend(week)
                }

                val insight = remember(summary, previous) { summary.reflection(previous) }
                if (insight != null) WeeklyReflectionCard(insight, start)
                DayPanel(selected, today, week[selectedIndex])
                if (summary.apps.isNotEmpty()) StatsPanel {
                    Text(stringResource(R.string.stats_by_app), color = Cream, fontWeight = FontWeight.Bold,
                        fontSize = 20.sp, modifier = Modifier.semantics { heading() })
                    Spacer(Modifier.height(4.dp))
                    val compare = summary.attemptsLastWeekSoFar != null
                    val period = if (compare) {
                        stringResource(R.string.stats_same_days, today.dayOfWeek.getDisplayName(TextStyle.FULL, locale))
                    } else {
                        stringResource(R.string.stats_date_range, monday.format(monthDay), today.format(monthDay))
                    }
                    Text(period, color = Fog, fontSize = 14.sp, lineHeight = 20.sp)
                    Spacer(Modifier.height(16.dp))
                    ExpandableApps("stats_weekly_apps", summary.apps) { Apps(it, compare) }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Lock, null, tint = Muted, modifier = Modifier.size(15.dp))
                Text(stringResource(R.string.stats_local), color = Muted, fontSize = 14.sp)
            }
        }
    }
}

@Composable
private fun StatsPanel(content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier = Modifier.fillMaxWidth(), color = Panel, shape = RoundedCornerShape(24.dp)) {
        Column(Modifier.padding(18.dp), content = content)
    }
}

@Composable
private fun WeekSelector(previous: Boolean, select: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Night)
        .selectableGroup().padding(4.dp).height(IntrinsicSize.Min)) {
        listOf(R.string.stats_this_week, R.string.stats_last_week).forEachIndexed { index, label ->
            val selected = previous == (index == 1)
            Box(Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp))
                .background(if (selected) Moss else Color.Transparent)
                .selectable(selected, role = Role.Tab) { select(index == 1) }.padding(6.dp),
                contentAlignment = Alignment.Center) {
                Text(stringResource(label), fontSize = 13.sp, lineHeight = 16.sp,
                    fontWeight = FontWeight.Bold, color = if (selected) Lime else Fog, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
internal fun Headline(summary: StatsSummary, previous: Boolean = false) {
    val count = if (previous) summary.lastWeek.sumOf { it.attemptCount } else summary.attemptsThisWeek
    val locale = LocalConfiguration.current.locales[0]
    val label = when {
        locale.language == "en" -> pluralStringResource(R.plurals.stats_blocked_attempts, count)
        previous -> stringResource(R.string.stats_legend_stopped)
        else -> pluralStringResource(R.plurals.stats_label, count)
    }
    Row(Modifier.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(count.toString(), color = Lime, fontSize = 48.sp, lineHeight = 54.sp,
            fontWeight = FontWeight.Black, letterSpacing = (-1).sp)
        Text(label, color = Cream, fontSize = 18.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
    }
    if (previous) return
    val last = summary.attemptsLastWeekSoFar ?: return
    Text(when {
        count < last -> stringResource(R.string.stats_trend_down, last - count)
        count > last -> stringResource(R.string.stats_trend_up, count - last)
        else -> stringResource(R.string.stats_trend_same)
    }.lowercase(locale).replaceFirstChar { it.titlecase(locale) },
        color = if (count < last) Lime else Fog, fontSize = 14.sp, lineHeight = 20.sp)
}

/** Also used by the static sample in onboarding. */
@Composable
internal fun WeekChart(label: String, days: List<DayStats>, max: Int, todayIndex: Int?) {
    Text(label, fontWeight = FontWeight.SemiBold, color = Cream)
    WeekBars(days, max, todayIndex)
}

@Composable
private fun WeekBars(
    days: List<DayStats>, peak: Int, todayIndex: Int?,
    start: LocalDate? = null, selected: LocalDate? = null, onSelect: ((LocalDate) -> Unit)? = null
) {
    val locale = LocalConfiguration.current.locales[0]
    val fullDate = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale) }
    Row(Modifier.fillMaxWidth().selectableGroup()) {
        days.forEachIndexed { index, day ->
            val date = start?.plusDays(index.toLong())
            val future = todayIndex != null && index > todayIndex
            val active = date != null && date == selected
            val interaction = if (date != null && onSelect != null && !future) {
                val description = stringResource(R.string.stats_day_description, date.format(fullDate),
                    metricLabel(R.string.stats_legend_stopped, day.attemptCount),
                    metricLabel(R.string.stats_legend_tag, day.nfcUnlocks),
                    metricLabel(R.string.stats_legend_emergency, day.recoveries))
                Modifier.testTag("stats_day_$date").selectable(active, role = Role.RadioButton) { onSelect(date) }
                    .semantics { contentDescription = description }
            } else Modifier
            Column(Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                .background(if (active) Moss else Color.Transparent).then(interaction).padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Column(Modifier.height(90.dp).width(18.dp), verticalArrangement = Arrangement.Bottom) {
                    if (!future) {
                        if (day.total == 0) {
                            Box(Modifier.fillMaxWidth().height(3.dp).background(Line, CircleShape))
                        } else {
                            // All days share a linear scale. Round only the outside corners.
                            Column(Modifier.fillMaxWidth().height((90f * day.total / peak).dp.coerceAtLeast(3.dp))
                                .clip(RoundedCornerShape(5.dp))) {
                                if (day.recoveries > 0) Box(Modifier.fillMaxWidth().weight(day.recoveries.toFloat()).background(Coral))
                                if (day.nfcUnlocks > 0) Box(Modifier.fillMaxWidth().weight(day.nfcUnlocks.toFloat()).background(Amber))
                                if (day.attemptCount > 0) Box(Modifier.fillMaxWidth().weight(day.attemptCount.toFloat()).background(Lime))
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                val weekday = java.time.DayOfWeek.of(index + 1).getDisplayName(TextStyle.NARROW, locale)
                Text(weekday, color = if (active) Lime else if (future) Muted else Fog, fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold, modifier = Modifier.clearAndSetSemantics {})
                if (date != null && LocalDensity.current.fontScale <= 1.35f) {
                    Box(Modifier.size(28.dp).background(if (active) Lime else Color.Transparent, CircleShape),
                        contentAlignment = Alignment.Center) {
                        Text(date.dayOfMonth.toString(), fontSize = 13.sp, fontWeight = FontWeight.Bold,
                            color = if (active) Night else if (future) Muted else Cream, modifier = Modifier.clearAndSetSemantics {})
                    }
                }
            }
        }
    }
}

@Composable
private fun metricLabel(label: Int, count: Int) =
    stringResource(R.string.stats_item_count, stringResource(label), count)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Legend(week: List<DayStats>) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        LegendItem(Lime, metricLabel(R.string.stats_legend_stopped, week.sumOf { it.attemptCount }))
        LegendItem(Amber, metricLabel(R.string.stats_legend_tag, week.sumOf { it.nfcUnlocks }))
        LegendItem(Coral, metricLabel(R.string.stats_legend_emergency, week.sumOf { it.recoveries }))
    }
}

@Composable
private fun LegendItem(color: Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(8.dp).background(color, CircleShape))
        Text(text, fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold, color = Fog)
    }
}

@Composable
private fun DayPanel(selected: LocalDate, today: LocalDate, day: DayStats) {
    val locale = LocalConfiguration.current.locales[0]
    val formatter = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale) }
    val dayName = if (selected == today) stringResource(R.string.tg_today)
        else selected.dayOfWeek.getDisplayName(TextStyle.FULL, locale)
    StatsPanel {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Default.CalendarToday, null, Modifier.size(18.dp), tint = Lime)
            Text(stringResource(R.string.stats_selected_date, dayName, selected.format(formatter)), fontSize = 17.sp,
                fontWeight = FontWeight.Bold, color = Cream,
                modifier = Modifier.testTag("stats_selected_day").semantics { heading(); liveRegion = LiveRegionMode.Polite })
        }
        Spacer(Modifier.height(12.dp))
        if (day.total == 0) {
            Text(stringResource(R.string.stats_empty_day), fontSize = 15.sp, color = Fog)
        } else {
            val totals = listOfNotNull(
                pluralStringResource(R.plurals.tg_attempts, day.attemptCount, day.attemptCount),
                if (day.nfcUnlocks > 0) pluralStringResource(R.plurals.stats_tag_count, day.nfcUnlocks, day.nfcUnlocks) else null,
                if (day.recoveries > 0) pluralStringResource(R.plurals.stats_recovery_count, day.recoveries, day.recoveries) else null
            )
            Text(totals.joinToString(" · "), color = Fog, fontSize = 15.sp, lineHeight = 21.sp,
                modifier = Modifier.testTag("stats_daily_totals"))
            if (day.blockedAttempts.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                HorizontalDivider(color = Line)
                val ranked = remember(day) { day.blockedAttempts.entries.sortedByDescending { it.value } }
                key(selected) {
                    ExpandableApps("stats_daily_apps", ranked) { rows ->
                        rows.forEach { (pkg, count) ->
                            Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                AppName(pkg, Modifier.weight(1f))
                                Text(count.toString(), fontWeight = FontWeight.Bold, color = Lime)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Keep the initial chart compact while making every contributor to its total discoverable. */
@Composable
private fun <T> ExpandableApps(tag: String, apps: List<T>, content: @Composable (List<T>) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    content(if (expanded) apps else apps.take(TOP_APP_LIMIT))
    if (apps.size > TOP_APP_LIMIT) {
        TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth().testTag(tag)) {
            Text(if (expanded) stringResource(R.string.stats_show_fewer)
                else pluralStringResource(R.plurals.stats_show_all, apps.size, apps.size))
        }
    }
}

@Composable
private fun AppName(pkg: String, modifier: Modifier) {
    val context = LocalContext.current
    key(pkg) {
        val label by produceState(pkg, context) {
            value = withContext(Dispatchers.IO) { InstalledApps.label(context, pkg) }
        }
        Text(label, modifier = modifier.padding(end = 8.dp), color = Cream, fontSize = 16.sp,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun Apps(apps: List<AppTrend>, compare: Boolean = true) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        apps.forEach { app ->
            val accent = when (app.change) {
                Change.FEWER -> Lime
                Change.SIMILAR -> Fog
                Change.MORE -> Amber
            }
            Row(Modifier.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppName(app.packageName, Modifier.weight(1f))
                if (compare) {
                    Text(app.lastWeek.toString(), color = Fog)
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, null, tint = Muted, modifier = Modifier.size(16.dp))
                }
                Text(app.thisWeek.toString(), color = if (compare) accent else Cream, fontWeight = FontWeight.Bold)
            }
        }
    }
}
