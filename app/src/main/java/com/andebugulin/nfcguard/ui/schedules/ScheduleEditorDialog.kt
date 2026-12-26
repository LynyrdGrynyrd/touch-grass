package com.andebugulin.nfcguard.ui.schedules

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.SchedulePlan
import com.andebugulin.nfcguard.DayTime
import com.andebugulin.nfcguard.Mode
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.Schedule
import com.andebugulin.nfcguard.ScheduleClock
import com.andebugulin.nfcguard.ScheduleClock.endMinuteOfDay
import com.andebugulin.nfcguard.ScheduleClock.startMinuteOfDay
import com.andebugulin.nfcguard.TimeSlot
import com.andebugulin.nfcguard.ui.GrassPalette.Amber
import com.andebugulin.nfcguard.ui.GrassPalette.Coral
import com.andebugulin.nfcguard.ui.GrassPalette.Cream
import com.andebugulin.nfcguard.ui.GrassPalette.Fog
import com.andebugulin.nfcguard.ui.GrassPalette.Lime
import com.andebugulin.nfcguard.ui.GrassPalette.Line
import com.andebugulin.nfcguard.ui.GrassPalette.Moss
import com.andebugulin.nfcguard.ui.GrassPalette.Night
import com.andebugulin.nfcguard.ui.GrassPalette.Panel
import com.andebugulin.nfcguard.ui.TestTags
import com.andebugulin.nfcguard.ui.components.AdaptiveRow
import com.andebugulin.nfcguard.ui.components.ScreenHeader
import com.andebugulin.nfcguard.ui.modes.actionLabel
import com.andebugulin.nfcguard.ui.puck.PuckButton
import java.time.DayOfWeek
import java.time.format.TextStyle

/** Keep unselected days' drafts for undo, but never include them in the saved schedule. */
internal fun scheduleDays(days: Set<Int>, starts: Map<Int, Int>, ends: Map<Int, Int>) =
    days.sorted().map { day ->
        val start = starts[day] ?: 9 * 60
        val end = ends[day] ?: ((start + 8 * 60) % ScheduleClock.MINUTES_PER_DAY)
        DayTime(day, start / 60, start % 60, end / 60, end % 60)
    }

@Composable
fun ScheduleEditorDialog(
    existingSchedule: Schedule? = null,
    modes: List<Mode>,
    activeModeIds: Set<String> = emptySet(),
    safeRegimeEnabled: Boolean = false,
    existingNames: List<String> = emptyList(),
    planState: AppState? = null,
    now: Long = System.currentTimeMillis(),
    onDismiss: () -> Unit,
    onSave: (String, TimeSlot, List<String>, Boolean) -> Unit
) {
    val id = existingSchedule?.id
    val initial = existingSchedule?.timeSlot?.dayTimes.orEmpty()
    var name by rememberSaveable(id) { mutableStateOf(existingSchedule?.name.orEmpty()) }
    var days by rememberSaveable(id) { mutableStateOf(initial.map { it.day }.toSet()) }
    var starts by rememberSaveable(id) { mutableStateOf(initial.associate { it.day to it.startMinuteOfDay }) }
    var ends by rememberSaveable(id) { mutableStateOf(initial.associate { it.day to it.endMinuteOfDay }) }
    var hasEnd by rememberSaveable(id) { mutableStateOf(existingSchedule?.hasEndTime ?: false) }
    var selected by rememberSaveable(id) { mutableStateOf(existingSchedule?.linkedModeIds.orEmpty().toSet()) }
    var pickerDay by rememberSaveable(id) { mutableStateOf<Int?>(null) }
    var editingEnd by rememberSaveable(id) { mutableStateOf(false) }
    val links = selected.filter { modeId -> modes.any { it.id == modeId } }
    val duplicate = name.isNotBlank() && existingNames.any { it.equals(name.trim(), ignoreCase = true) }
    val times = scheduleDays(days, starts, ends)
    val invalid = hasEnd && times.any { it.startMinuteOfDay == it.endMinuteOfDay }
    val canSave = name.isNotBlank() && !duplicate && times.isNotEmpty() && links.isNotEmpty() && !invalid

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false
    )) {
        Box(Modifier.fillMaxSize().background(Night).windowInsetsPadding(WindowInsets.safeDrawing),
            contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 560.dp).fillMaxSize()) {
                ScreenHeader(stringResource(if (id == null) R.string.sched_new_schedule else R.string.sched_edit_schedule),
                    onBack = onDismiss, titleFontSize = 21.sp, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                    TextButton(onClick = onDismiss, modifier = Modifier.testTag(TestTags.Schedules.EDITOR_CANCEL)) {
                        Text(stringResource(R.string.home_cancel), color = Fog)
                    }
                }
                Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    if (existingSchedule != null && isInScheduleTime(existingSchedule)) {
                        Text(stringResource(R.string.sched_this_schedule_is_within_its), color = Amber)
                    }
                    OutlinedTextField(value = name, onValueChange = { if (it.length <= 30) name = it },
                        singleLine = true, modifier = Modifier.fillMaxWidth().testTag(TestTags.Schedules.EDITOR_NAME),
                        label = { Text(actionLabel(R.string.sched_schedule_name), fontSize = 14.sp) },
                        isError = duplicate, shape = RoundedCornerShape(16.dp),
                        colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Cream, unfocusedTextColor = Cream,
                            focusedLabelColor = Lime, unfocusedLabelColor = Fog, focusedBorderColor = Lime,
                            unfocusedBorderColor = Line, cursorColor = Lime, errorTextColor = Cream),
                        supportingText = {
                            if (duplicate) Text(stringResource(R.string.sched_a_schedule_with_this_name), color = Coral)
                            else Text(stringResource(R.string.modes_name_length, name.length, 30), color = Fog)
                        })
                    EditorHeading(actionLabel(R.string.sched_days_times))
                    ScheduleDays(days, onChange = { days = it })
                    if (times.isEmpty()) Text(stringResource(R.string.schedule_pick_days), color = Fog)
                    Surface(shape = RoundedCornerShape(22.dp), color = Panel) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .testTag(TestTags.Schedules.EDITOR_CUSTOM_END_TIMES)
                                .toggleable(hasEnd, role = Role.Switch, onValueChange = { hasEnd = it }),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(actionLabel(R.string.sched_custom_end_times), modifier = Modifier.weight(1f),
                                    color = Cream, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                Switch(checked = hasEnd, onCheckedChange = null,
                                    colors = SwitchDefaults.colors(checkedTrackColor = Lime, checkedThumbColor = Night,
                                        uncheckedTrackColor = Moss, uncheckedThumbColor = Fog))
                            }
                            if (!hasEnd) Text(stringResource(R.string.schedule_start_only), color = Fog,
                                fontSize = 14.sp, lineHeight = 20.sp)
                            times.forEach { time ->
                                HorizontalDivider(color = Line)
                                DayEditor(time, hasEnd, onChoose = { end ->
                                    editingEnd = end
                                    pickerDay = time.day
                                })
                                if (times.size > 1 && time == times.first() &&
                                    times.any { it.startMinuteOfDay != time.startMinuteOfDay ||
                                        (hasEnd && it.endMinuteOfDay != time.endMinuteOfDay) }) {
                                    TextButton(onClick = {
                                        starts = starts + days.associateWith { time.startMinuteOfDay }
                                        if (hasEnd) ends = ends + days.associateWith { time.endMinuteOfDay }
                                    }) {
                                        Icon(Icons.Default.ContentCopy, null, Modifier.size(17.dp), tint = Lime)
                                        Spacer(Modifier.width(8.dp))
                                        Text(stringResource(R.string.schedule_apply_all), color = Lime)
                                    }
                                }
                            }
                        }
                    }
                    if (planState != null && times.isNotEmpty() && !invalid && links.isNotEmpty()) {
                        val draft = Schedule(id ?: "", name, TimeSlot(times), links, hasEnd)
                        val clashes = remember(planState, now, draft.timeSlot, links, hasEnd) {
                            val preview = planState.copy(
                                schedules = planState.schedules.filterNot { it.id == id } + draft
                            )
                            val week = SchedulePlan.week(preview, now)
                            val proposed = week.filter { it.schedule.id == draft.id }
                            week.filter { other -> proposed.any { it.overlaps(other) } }
                        }
                        OverlapNotice(draft, clashes, planState)
                    }
                    EditorHeading(actionLabel(R.string.sched_linked_modes))
                    if (safeRegimeEnabled && links.any { it in activeModeIds }) {
                        Text(stringResource(R.string.schedule_active_save), color = Amber, fontSize = 14.sp)
                    }
                    if (modes.isEmpty()) Text(stringResource(R.string.sched_no_modes_created_yet), color = Fog)
                    modes.forEach { mode ->
                        val checked = mode.id in selected
                        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(16.dp))
                            .background(if (checked) Moss else Panel).testTag(TestTags.Schedules.linkedMode(mode.id))
                            .toggleable(checked, role = Role.Checkbox) { selected = if (it) selected + mode.id else selected - mode.id }
                            .padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Checkbox(checked, onCheckedChange = null, colors = CheckboxDefaults.colors(
                                checkedColor = Lime, uncheckedColor = Fog, checkmarkColor = Night))
                            Column(Modifier.weight(1f)) {
                                Text(mode.name, fontWeight = FontWeight.Bold, color = Cream)
                                if (mode.id in activeModeIds) Text(actionLabel(R.string.sched_currently_active),
                                    color = Amber, fontSize = 13.sp)
                            }
                        }
                    }
                }
                PuckButton(actionLabel(if (id == null) R.string.modes_create else R.string.modes_save),
                    onClick = { onSave(name.trim(), TimeSlot(times), links, hasEnd) }, enabled = canSave,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp).testTag(TestTags.Schedules.EDITOR_CONFIRM))
            }
        }
    }

    val editing = times.find { it.day == pickerDay }
    if (editing != null) {
        val value = if (editingEnd) editing.endMinuteOfDay else editing.startMinuteOfDay
        ModernTimePickerDialog(value / 60, value % 60, onDismiss = { pickerDay = null }) { hour, minute ->
            val updated = editing.day to (hour * 60 + minute)
            if (editingEnd) ends = ends + updated else starts = starts + updated
            pickerDay = null
        }
    }
}

@Composable
private fun EditorHeading(label: String) {
    Text(label, color = Cream, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ScheduleDays(days: Set<Int>, onChange: (Set<Int>) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val scale = LocalDensity.current.fontScale
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (preset in listOf((1..5).toList(), listOf(6, 7), (1..7).toList())) {
                val chosen = days == preset.toSet()
                TextButton(onClick = { onChange(if (chosen) emptySet() else preset.toSet()) },
                    contentPadding = PaddingValues(horizontal = 8.dp), modifier = Modifier.heightIn(min = 48.dp)
                        .semantics { selected = chosen }) {
                    Text(daysLabel(preset), color = if (chosen) Lime else Fog)
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val compact = maxWidth < 360.dp || scale > 1.1f
            val columns = if (!compact) 7 else if (scale > 1.5f) 2 else 4
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (week in (1..7).toList().chunked(columns)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (day in week) {
                            val chosen = day in days
                            val full = DayOfWeek.of(day).getDisplayName(TextStyle.FULL, locale)
                            val short = DayOfWeek.of(day).getDisplayName(
                                if (compact) TextStyle.SHORT else TextStyle.NARROW, locale)
                            Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(14.dp))
                                .background(if (chosen) Lime else Panel).testTag(TestTags.Schedules.day(day))
                                .toggleable(chosen, role = Role.Checkbox) { onChange(if (it) days + day else days - day) }
                                .semantics { contentDescription = full }, contentAlignment = Alignment.Center) {
                                Text(short, fontWeight = FontWeight.Bold, color = if (chosen) Night else Cream,
                                    modifier = Modifier.clearAndSetSemantics {})
                            }
                        }
                        repeat(columns - week.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun DayEditor(time: DayTime, hasEnd: Boolean, onChoose: (Boolean) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val day = DayOfWeek.of(time.day).getDisplayName(TextStyle.FULL, locale)
    val invalid = hasEnd && time.startMinuteOfDay == time.endMinuteOfDay
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(day, color = Cream, fontWeight = FontWeight.SemiBold)
        for (end in if (hasEnd) listOf(false, true) else listOf(false)) {
            val label = stringResource(when {
                !end -> R.string.schedule_from
                time.endMinuteOfDay < time.startMinuteOfDay -> R.string.sched_until_next_day
                else -> R.string.sched_until
            })
            val value = ScheduleClock.format(if (end) time.endMinuteOfDay else time.startMinuteOfDay)
            val description = stringResource(R.string.schedule_time_description, day, label, value)
            AdaptiveRow(Modifier.fillMaxWidth(), minMainWidth = 100.dp, spacing = 6.dp, main = {
                Text(label, fontSize = 14.sp, color = Fog)
            }, trailing = {
                Surface(onClick = { onChoose(end) }, color = Moss, shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.testTag(if (end) TestTags.Schedules.endTime(time.day)
                        else TestTags.Schedules.startTime(time.day)).semantics { contentDescription = description }) {
                    Box(Modifier.heightIn(min = 48.dp).padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
                        Text(value, fontWeight = FontWeight.Bold, color = if (invalid) Coral else Lime, fontSize = 18.sp)
                    }
                }
            })
        }
        if (invalid) Text(stringResource(R.string.sched_end_time_must_differ_from), fontSize = 14.sp,
            color = Coral, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
}
