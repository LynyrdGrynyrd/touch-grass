package com.andebugulin.nfcguard.ui.modes

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.FocusRitual
import com.andebugulin.nfcguard.Mode
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.RitualWindow
import com.andebugulin.nfcguard.Schedule
import com.andebugulin.nfcguard.ScheduleClock
import com.andebugulin.nfcguard.ui.GrassPalette.Amber
import com.andebugulin.nfcguard.ui.GrassPalette.Coral
import com.andebugulin.nfcguard.ui.GrassPalette.Cream
import com.andebugulin.nfcguard.ui.GrassPalette.Fog
import com.andebugulin.nfcguard.ui.GrassPalette.Lime
import com.andebugulin.nfcguard.ui.GrassPalette.Line
import com.andebugulin.nfcguard.ui.GrassPalette.Moss
import com.andebugulin.nfcguard.ui.GrassPalette.Night
import com.andebugulin.nfcguard.ui.GrassPalette.Panel
import com.andebugulin.nfcguard.ui.components.AdaptiveRow
import com.andebugulin.nfcguard.ui.components.ScreenHeader
import com.andebugulin.nfcguard.ui.puck.PuckButton
import com.andebugulin.nfcguard.ui.puck.loadTrialApps
import com.andebugulin.nfcguard.ui.schedules.ModernTimePickerDialog
import com.andebugulin.nfcguard.ui.schedules.ScheduleDays
import com.andebugulin.nfcguard.ui.schedules.TimeRange
import com.andebugulin.nfcguard.ui.schedules.daysLabel
import com.andebugulin.nfcguard.ui.schedules.timeLabel
import com.andebugulin.nfcguard.ui.schedules.transitionLabel
import com.andebugulin.nfcguard.ui.visibleClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class RitualPreset(
    val label: Int,
    val reminder: Int,
    val icon: ImageVector,
    val color: Color,
    val window: RitualWindow
) {
    WORK(R.string.ritual_work, R.string.ritual_work_note, Icons.Default.Work, Lime,
        RitualWindow((1..5).toSet(), 9 * 60, 12 * 60)),
    STUDY(R.string.ritual_study, R.string.ritual_study_note, Icons.AutoMirrored.Filled.MenuBook, Amber,
        RitualWindow((1..5).toSet(), 16 * 60, 17 * 60)),
    FAMILY(R.string.ritual_family, R.string.ritual_family_note, Icons.Default.Favorite, Coral,
        RitualWindow((1..7).toSet(), 18 * 60, 20 * 60)),
    BEDTIME(R.string.ritual_bedtime, R.string.ritual_bedtime_note, Icons.Default.Bedtime, Color(0xFFCBBEFF),
        RitualWindow((1..7).toSet(), 22 * 60, 7 * 60))
}

@Composable
internal fun RitualLink(onClick: () -> Unit) {
    Surface(onClick = onClick, modifier = Modifier.fillMaxWidth().testTag("ritual:open"),
        color = Moss, shape = RoundedCornerShape(18.dp)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Default.AutoAwesome, null, tint = Lime)
            Text(stringResource(R.string.rituals_open), Modifier.weight(1f), color = Cream,
                fontWeight = FontWeight.SemiBold)
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Lime)
        }
    }
}

@Composable
private fun RitualPage(
    title: String, onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit
) {
    BackHandler(onBack = onBack)
    Box(Modifier.fillMaxSize().background(Night).windowInsetsPadding(WindowInsets.safeDrawing).imePadding(),
        contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxSize()) {
            ScreenHeader(title, onBack, titleFontSize = 22.sp,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), actions = actions)
            content()
        }
    }
}

@Composable
private fun windowLabel(window: RitualWindow): String =
    daysLabel(window.days.sorted()) + " · " + timeLabel(TimeRange(window.start, window.end))

@Composable
internal fun RitualPicker(onBack: () -> Unit, onPick: (RitualPreset) -> Unit) {
    RitualPage(stringResource(R.string.rituals), onBack) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp, 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.rituals_intro), Modifier.semantics { heading() },
                color = Cream, fontSize = 27.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.rituals_hint), color = Fog, fontSize = 15.sp)
            for (preset in RitualPreset.entries) {
                Surface(onClick = { onPick(preset) }, color = Panel, shape = RoundedCornerShape(22.dp),
                    modifier = Modifier.fillMaxWidth().testTag("ritual:" + preset.name)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Icon(preset.icon, null, tint = preset.color, modifier = Modifier.size(36.dp)
                                .background(preset.color.copy(alpha = 0.13f), CircleShape).padding(7.dp))
                            Text(stringResource(preset.label), Modifier.weight(1f), color = Cream,
                                fontWeight = FontWeight.Bold, fontSize = 18.sp)
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Fog)
                        }
                        Text(stringResource(preset.reminder), color = Cream, fontSize = 15.sp)
                        Text(windowLabel(preset.window), color = preset.color, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
    }
}

@Composable
internal fun RitualEditor(
    preset: RitualPreset, state: AppState, onBack: () -> Unit,
    onCreate: (FocusRitual, (Boolean) -> Unit) -> Unit
) {
    val context = LocalContext.current
    val apps by produceState<List<AppInfo>?>(null, context) {
        value = withContext(Dispatchers.IO) {
            // If a restricted profile hides launcher information, offer no apps.
            try { loadTrialApps(context) } catch (_: SecurityException) { emptyList() }
        }
    }
    RitualForm(preset, state, apps, onBack, onCreate)
}

@Composable
private fun ritualFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = Cream, unfocusedTextColor = Cream, cursorColor = Lime,
    focusedBorderColor = Lime, unfocusedBorderColor = Line,
    focusedLabelColor = Lime, unfocusedLabelColor = Fog
)

@Composable
internal fun RitualForm(
    preset: RitualPreset, state: AppState, apps: List<AppInfo>?, onBack: () -> Unit,
    onCreate: (FocusRitual, (Boolean) -> Unit) -> Unit
) {
    val title = stringResource(preset.label)
    val reminder = stringResource(preset.reminder)
    var name by rememberSaveable(preset) {
        val names = (state.modes.map { it.name } + state.schedules.map { it.name }).map { it.trim().lowercase() }.toSet()
        mutableStateOf(generateSequence(1) { it + 1 }.map { if (it == 1) title else "$title $it" }
            .first { it.lowercase() !in names })
    }
    var intention by rememberSaveable(preset) { mutableStateOf(reminder) }
    var selected by rememberSaveable(preset) { mutableStateOf(emptyList<String>()) }
    var editingApps by rememberSaveable { mutableStateOf(false) }
    var scheduled by rememberSaveable(preset) { mutableStateOf(false) }
    var days by rememberSaveable(preset) { mutableStateOf(preset.window.days) }
    var start by rememberSaveable(preset) { mutableIntStateOf(preset.window.start) }
    var end by rememberSaveable(preset) { mutableIntStateOf(preset.window.end) }
    var pickingEnd by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var saving by remember { mutableStateOf(false) }
    var failed by rememberSaveable { mutableStateOf(false) }
    val scroll = rememberScrollState()
    if (editingApps) {
        RitualApps(apps, selected, onToggle = { id ->
            selected = if (id in selected) selected - id else selected + id
        }, onBack = { editingApps = false })
        return
    }
    val picked = remember(apps, selected) { apps.orEmpty().filter { it.packageName in selected } }
    val window = RitualWindow(days, start, end)
    val draft = FocusRitual(name, intention, picked.map { it.packageName }, window.takeIf { scheduled })
    val taken = draft.nameTaken(state)
    val valid = name.isNotBlank() && !taken && picked.isNotEmpty() && (!scheduled || window.valid)
    RitualPage(title, onBack = { if (!saving) onBack() }) {
        Column(Modifier.fillMaxWidth().verticalScroll(scroll).padding(20.dp, 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            OutlinedTextField(name, { if (it.length <= 30) name = it },
                Modifier.fillMaxWidth().testTag("ritual:name"), label = { Text(stringResource(R.string.ritual_name)) },
                colors = ritualFieldColors(), singleLine = true, isError = taken)
            if (taken) Text(stringResource(R.string.ritual_name_taken), color = Coral)
            OutlinedTextField(intention, { intention = Mode.intentionDraft(it) },
                Modifier.fillMaxWidth().testTag("ritual:note"), label = { Text(stringResource(R.string.mode_intention_label)) },
                colors = ritualFieldColors(), minLines = 2, supportingText = {
                    Text(stringResource(R.string.mode_intention_privacy), color = Fog)
                })
            Surface(onClick = { editingApps = true }, modifier = Modifier.fillMaxWidth().testTag("ritual:apps"),
                color = Moss, shape = RoundedCornerShape(20.dp)) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(R.string.ritual_apps), color = Cream, fontWeight = FontWeight.Bold)
                        Text(if (picked.isEmpty()) stringResource(R.string.ritual_apps_pick)
                            else picked.joinToString { it.appName }, color = Lime)
                    }
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Lime)
                }
            }
            Row(Modifier.fillMaxWidth().testTag("ritual:schedule")
                .toggleable(scheduled, role = Role.Switch) { scheduled = it }.padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.ritual_schedule), color = Cream, fontWeight = FontWeight.Bold)
                    if (window.valid) Text(windowLabel(window), color = preset.color)
                }
                Switch(scheduled, onCheckedChange = null, colors = SwitchDefaults.colors(
                    checkedThumbColor = Night, checkedTrackColor = Lime, uncheckedTrackColor = Moss, uncheckedThumbColor = Fog))
            }
            if (scheduled) {
                ScheduleDays(days) { days = it }
                TimeButton(stringResource(R.string.schedule_from), start) { pickingEnd = false }
                TimeButton(stringResource(if (end < start) R.string.ritual_tomorrow else R.string.ritual_end), end) { pickingEnd = true }
                when {
                    days.isEmpty() -> Text(stringResource(R.string.schedule_pick_days), color = Coral)
                    start == end -> Text(stringResource(R.string.ritual_same_time), color = Coral)
                }
            }
            RitualReview(draft, valid)
            if (failed) Text(stringResource(R.string.ritual_error),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = Coral)
            val saveLabel = if (scheduled) R.string.ritual_save_both else R.string.ritual_save
            PuckButton(
                text = stringResource(saveLabel),
                onClick = {
                    if (!saving) {
                        saving = true
                        onCreate(draft) { success ->
                            saving = false
                            failed = !success
                        }
                    }
                },
                modifier = Modifier.testTag("ritual:save"),
                enabled = valid && !saving
            )
        }
    }
    pickingEnd?.let { isEnd ->
        val value = if (isEnd) end else start
        ModernTimePickerDialog(value / 60, value % 60, onDismiss = { pickingEnd = null }) { h, m ->
            if (isEnd) end = h * 60 + m else start = h * 60 + m
            pickingEnd = null
        }
    }
}

/** Keep the mode and app count close to Save even when large type puts the fields several screens above. */
@Composable
private fun RitualReview(draft: FocusRitual, valid: Boolean) {
    Column(Modifier.fillMaxWidth().testTag("ritual:review").semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (valid) {
            val count = draft.apps.size
            val summary = pluralStringResource(R.plurals.mode_block_summary, count, count)
            Text(draft.name.trim() + " · " + summary, color = Cream, fontWeight = FontWeight.Bold)
        }
        val window = draft.window
        if (window != null && window.valid) {
            val now by visibleClock(listOf(0L))
            val preview = Schedule("preview", draft.name, window.timeSlot(), listOf("preview"), hasEndTime = true)
            if (valid) Text(windowLabel(window), color = Cream)
            transitionLabel(preview, active = false, now = now)?.let {
                Text(it, color = Lime, fontWeight = FontWeight.Bold)
            }
        }
        Text(stringResource(if (window != null) R.string.ritual_auto else R.string.ritual_manual), color = Fog)
    }
}

@Composable
private fun TimeButton(label: String, time: Int, onClick: () -> Unit) {
    Surface(onClick = onClick, modifier = Modifier.fillMaxWidth(), color = Panel, shape = RoundedCornerShape(16.dp)) {
        AdaptiveRow(Modifier.padding(16.dp), spacing = 8.dp, main = {
            Text(label, color = Cream)
        }, trailing = {
            Text(ScheduleClock.format(time), color = Lime, fontWeight = FontWeight.Bold)
        })
    }
}

@Composable
private fun RitualApps(apps: List<AppInfo>?, selected: List<String>, onToggle: (String) -> Unit, onBack: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val filtered = remember(apps, query) { apps.orEmpty().filter { it.appName.contains(query.trim(), ignoreCase = true) } }
    // Keep confirmation reachable when search opens the keyboard on a short screen.
    RitualPage(stringResource(R.string.ritual_apps), onBack, actions = {
        FilledIconButton(onClick = onBack, modifier = Modifier.testTag("ritual:done"),
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = Lime, contentColor = Night)) {
            Icon(Icons.Default.Check, stringResource(R.string.tg_done))
        }
    }) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(16.dp, 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().testTag("ritual:search"),
                    singleLine = true, colors = ritualFieldColors(), label = { Text(stringResource(R.string.tg_find_apps)) },
                    trailingIcon = {
                        if (query.isNotEmpty()) IconButton(onClick = { query = "" }) {
                            Icon(Icons.Default.Clear, stringResource(R.string.tg_clear_search), tint = Cream)
                        }
                    })
            }
            if (filtered.isEmpty()) item {
                Text(stringResource(when {
                    apps == null -> R.string.tg_loading_apps
                    apps.isEmpty() -> R.string.ritual_no_apps
                    else -> R.string.mode_no_results
                }), color = Fog)
            }
            items(filtered, key = { it.packageName }) { app ->
                AppItem(app, app.packageName in selected) { onToggle(app.packageName) }
            }
        }
    }
}
