package com.andebugulin.nfcguard.ui.schedules

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import java.util.TimeZone
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.andebugulin.nfcguard.ActivationResult
import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.Mode
import com.andebugulin.nfcguard.NfcTag
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.Schedule
import com.andebugulin.nfcguard.ScheduleClock
import com.andebugulin.nfcguard.ui.BLOCK_MODE_CONFLICT_MESSAGE
import com.andebugulin.nfcguard.ui.GrassPalette.Amber
import com.andebugulin.nfcguard.ui.GrassPalette.Cream
import com.andebugulin.nfcguard.ui.GrassPalette.Fog
import com.andebugulin.nfcguard.ui.GrassPalette.Lime
import com.andebugulin.nfcguard.ui.GrassPalette.Line
import com.andebugulin.nfcguard.ui.GrassPalette.Night
import com.andebugulin.nfcguard.ui.GrassPalette.Panel
import com.andebugulin.nfcguard.ui.GuardianTheme
import com.andebugulin.nfcguard.ui.GuardianViewModel
import com.andebugulin.nfcguard.ui.TestTags
import com.andebugulin.nfcguard.ui.components.AdaptiveRow
import com.andebugulin.nfcguard.ui.components.DialogKind
import com.andebugulin.nfcguard.ui.components.GuardianDialog
import com.andebugulin.nfcguard.ui.components.ScreenHeader
import com.andebugulin.nfcguard.ui.components.SelectableOption
import com.andebugulin.nfcguard.ui.actionLabel
import com.andebugulin.nfcguard.ui.puck.PuckButton
import com.andebugulin.nfcguard.ui.puck.PuckLandscape
import com.andebugulin.nfcguard.ui.rememberPermissionRefresh
import com.andebugulin.nfcguard.ui.safety.SafeRegimeChallengeDialog
import com.andebugulin.nfcguard.ui.visibleClock
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.coroutines.launch

private data class ReviewedStart(
    val state: AppState, val schedule: Schedule, val at: Long, val skip: Boolean
)

enum class ScheduleState {
    NONE,        // Not in schedule time OR schedule ended
    ACTIVE,      // Schedule activated modes (currently running)
    DEACTIVATED  // User deactivated during schedule time
}

internal fun isInScheduleTime(schedule: Schedule): Boolean {
    val moment = ScheduleClock.momentOf(System.currentTimeMillis())
    return ScheduleClock.isRunning(schedule, moment.day, moment.minuteOfDay)
}

internal fun scheduleStateAt(schedule: Schedule, state: AppState, moment: ScheduleClock.Moment): ScheduleState {
    if (!ScheduleClock.isRunning(state, schedule, moment.day, moment.minuteOfDay)) return ScheduleState.NONE
    if (schedule.id in state.deactivatedSchedules) return ScheduleState.DEACTIVATED
    // A mode may be running manually or under a different schedule.
    return if (schedule.id in state.activeSchedules) ScheduleState.ACTIVE else ScheduleState.NONE
}

/** Protect existing links too, even if the edit removes the last active one. */
internal fun Schedule.hasActiveLinks(state: AppState) = linkedModeIds.any { it in state.activeModes }

@Composable
fun SchedulesScreen(
    viewModel: GuardianViewModel,
    onBack: () -> Unit,
    onModes: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val permissionKey by rememberPermissionRefresh()
    val exactAlarmAvailable = remember(context, permissionKey) {
        context.getSystemService(android.app.AlarmManager::class.java)
            ?.let(com.andebugulin.nfcguard.sync.AlarmDelivery::canDeliverExactly) == true
    }
    val appState by viewModel.appState.collectAsStateWithLifecycle()
    val safeRegimeEnabled by viewModel.safeRegimeEnabled.collectAsStateWithLifecycle()
    val challengeDuration by viewModel.challengeDurationSeconds.collectAsStateWithLifecycle()
    val now by visibleClock(listOf(0L))
    val moment = remember(now) { ScheduleClock.momentOf(now) }
    val available = appState.modes.filterNot { it.tapToToggle }
    var showWeek by rememberSaveable { mutableStateOf(false) }
    var requested by remember { mutableStateOf<ReviewedStart?>(null) }
    if (showWeek) {
        BackHandler { showWeek = false }
        WeekAheadScreen(appState, now) { showWeek = false }
        return
    }
    var creating by rememberSaveable { mutableStateOf(false) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var taggingId by rememberSaveable { mutableStateOf<String?>(null) }
    var deletingId by remember { mutableStateOf<String?>(null) }

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var challengeDescription by remember { mutableStateOf("") }
    // A challenge interrupted by recreation must never commit an action.
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    fun guard(needed: Boolean, description: Int, action: () -> Unit) {
        if (safeRegimeEnabled && needed) {
            challengeDescription = context.getString(description)
            pending = action
        } else action()
    }
    val openEditor: () -> Unit = {
        if (available.isEmpty()) onModes?.invoke() else creating = true
    }

    Scaffold(
        snackbarHost = {
            SnackbarHost(hostState = snackbarHostState) { data ->
                Snackbar(snackbarData = data, containerColor = GuardianTheme.ErrorDark,
                    contentColor = GuardianTheme.ErrorText, shape = RoundedCornerShape(16.dp))
            }
        },
        containerColor = Night
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 560.dp).fillMaxSize()) {
                ScreenHeader(title = stringResource(R.string.home_schedules), onBack = onBack) {
                    if (appState.schedules.isNotEmpty() && available.isNotEmpty()) {
                        TextButton(onClick = openEditor, modifier = Modifier.testTag(TestTags.Schedules.ADD)) {
                            Icon(Icons.Default.Add, null, Modifier.size(20.dp), tint = Lime)
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.schedule_new), color = Cream, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    if (!exactAlarmAvailable) {
                        item {
                            Surface(
                                color = Amber.copy(alpha = .1f), shape = RoundedCornerShape(18.dp),
                                modifier = Modifier.fillMaxWidth(), onClick = {
                                    val uri = Uri.fromParts("package", context.packageName, null)
                                    runCatching {
                                        val action = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
                                            Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM
                                        else Settings.ACTION_APPLICATION_DETAILS_SETTINGS
                                        context.startActivity(Intent(action, uri))
                                    }.recoverCatching {
                                        context.startActivity(Intent(Settings.ACTION_SETTINGS))
                                    }.onFailure {
                                        scope.launch {
                                            snackbarHostState.showSnackbar(context.getString(R.string.schedule_alarm_help))
                                        }
                                    }
                                }
                            ) {
                                Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Icon(Icons.Default.Alarm, null, tint = Amber, modifier = Modifier.size(20.dp))
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(stringResource(R.string.tg_schedule_delayed), color = Amber,
                                            fontSize = 14.sp, lineHeight = 20.sp)
                                        Text(stringResource(R.string.schedule_alarm_settings), color = Cream,
                                            fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                    }
                                }
                            }
                        }
                    }
                    if (appState.schedules.isEmpty() || available.isEmpty()) {
                        item {
                            ScheduleSetup(
                                hasModes = appState.modes.isNotEmpty(),
                                available = available.isNotEmpty(),
                                canContinue = onModes != null || available.isNotEmpty(),
                                onClick = openEditor
                            )
                        }
                    }
                    if (appState.schedules.any { it.linkedModeIds.isNotEmpty() }) {
                        item { WeekAheadLink(appState, now) { showWeek = true } }
                    }
                    items(appState.schedules.size, key = { appState.schedules[it].id }) { index ->
                        val schedule = appState.schedules[index]
                        val state = scheduleStateAt(schedule, appState, moment)
                        val running = state == ScheduleState.ACTIVE && appState.activeModes.isNotEmpty()
                        ScheduleCard(
                            schedule = schedule,
                            modes = appState.modes,
                            scheduleState = state,
                            isInTimeRange = ScheduleClock.isRunning(appState, schedule, moment.day, moment.minuteOfDay),
                            now = now,
                            skipped = appState.skippedScheduleStarts[schedule.id].orEmpty(),
                            heldEnd = ScheduleClock.heldEnd(appState, schedule.id),
                            onNext = { time, skip -> requested = ReviewedStart(appState, schedule, time, skip) },
                            onActivate = {
                                val result = viewModel.activateScheduleManually(schedule.id)
                                if (result == ActivationResult.BLOCK_MODE_CONFLICT) {
                                    scope.launch { snackbarHostState.showSnackbar(context.getString(BLOCK_MODE_CONFLICT_MESSAGE)) }
                                }
                            },
                            onLinkTags = if (appState.nfcTags.isEmpty()) null else ({ taggingId = schedule.id }),
                            onEdit = {
                                guard(running, R.string.sched_editing_an_active_schedule_could) {
                                    editingId = schedule.id
                                }
                            },
                            onDelete = {
                                guard(running || schedule.hasActiveLinks(appState), R.string.sched_deleting_an_active_schedule_could) {
                                    deletingId = schedule.id
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    requested?.let { request ->
        val schedule = request.schedule
        val skip = request.skip
        GuardianDialog(
            title = stringResource(if (skip) R.string.plan_skip_title else R.string.plan_restore_title),
            kind = DialogKind.Edit,
            message = stringResource(if (skip) R.string.plan_skip_message else R.string.plan_restore_message,
                schedule.name, startDescription(request.at)),
            confirmLabel = stringResource(if (skip) R.string.plan_skip else R.string.plan_undo),
            confirmModifier = Modifier.testTag("schedule:confirmStart"),
            onConfirm = {
                requested = null
                val guarded = schedule.id in appState.activeSchedules || schedule.hasActiveLinks(appState) ||
                    schedule.linkedModeIds.any { it in appState.timedModeReactivations }
                guard(guarded, R.string.plan_protect) {
                    viewModel.changeNextStart(request.state, schedule, request.at, skip,
                        passedChallenge = guarded && safeRegimeEnabled) { saved ->
                        if (!saved) scope.launch {
                            snackbarHostState.showSnackbar(context.getString(R.string.plan_stale))
                        }
                    }
                }
            },
            dismissLabel = stringResource(R.string.home_cancel),
            onDismiss = { requested = null }
        )
    }

    appState.schedules.find { it.id == taggingId }?.let { schedule ->
        ScheduleTagsDialog(schedule, appState.modes, appState.nfcTags,
            onDismiss = { taggingId = null },
            onConfirm = { tagIds ->
                viewModel.linkTagsToScheduleModes(schedule.id, tagIds)
                taggingId = null
            })
    }

    val editing = appState.schedules.find { it.id == editingId }
    if (creating || editing != null) {
        fun closeEditor() {
            creating = false
            editingId = null
        }
        ScheduleEditorDialog(
            existingSchedule = editing,
            planState = appState,
            now = now,
            modes = available,
            activeModeIds = appState.activeModes,
            safeRegimeEnabled = safeRegimeEnabled,
            existingNames = appState.schedules.filter { it.id != editingId }.map { it.name },
            onDismiss = ::closeEditor,
            onSave = { name, times, links, ends ->
                val active = editing != null && (editing.hasActiveLinks(appState) ||
                    scheduleStateAt(editing, appState, moment) == ScheduleState.ACTIVE)
                val message = if (editing == null) R.string.sched_creating_a_schedule_linked_to
                    else R.string.sched_modifying_this_schedule_while_modes
                guard(active || links.any { it in appState.activeModes }, message) {
                    if (editing == null) viewModel.addSchedule(name, times, links, ends)
                    else viewModel.updateSchedule(editing.id, name, times, links, ends)
                    closeEditor()
                }
            }
        )
    }

    appState.schedules.find { it.id == deletingId }?.let { schedule ->
        val active = scheduleStateAt(schedule, appState, moment) == ScheduleState.ACTIVE
        GuardianDialog(
            title = stringResource(R.string.sched_delete_schedule),
            kind = DialogKind.Delete,
            message = schedule.name,
            confirmLabel = actionLabel(R.string.modes_delete),
            confirmModifier = Modifier.testTag(TestTags.Schedules.DELETE_CONFIRM),
            confirmColor = GuardianTheme.Error,
            dismissLabel = stringResource(R.string.home_cancel),
            dismissModifier = Modifier.testTag(TestTags.Schedules.DELETE_CANCEL),
            onDismiss = { deletingId = null },
            onConfirm = {
                deletingId = null
                viewModel.deleteSchedule(schedule.id)
            }
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val count = schedule.linkedModeIds.size
                Text(pluralStringResource(R.plurals.common_linked_modes, count, count), color = Fog)
                if (active && count > 0) Text(stringResource(R.string.sched_linked_modes_will_stay_active), color = Amber)
                Text(stringResource(R.string.modes_this_action_cannot_be_undone), color = GuardianTheme.ErrorText)
            }
        }
    }

    pending?.let { action ->
        SafeRegimeChallengeDialog(actionDescription = challengeDescription, totalDurationSeconds = challengeDuration,
            onComplete = {
                pending = null
                action()
            }, onCancel = { pending = null })
    }
}

@Composable
private fun ScheduleSetup(hasModes: Boolean, available: Boolean, canContinue: Boolean, onClick: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Surface(color = Panel, shape = RoundedCornerShape(26.dp)) {
            Column {
                Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.schedule_empty_title), fontWeight = FontWeight.Bold,
                        fontSize = 26.sp, lineHeight = 32.sp, color = Cream, modifier = Modifier.semantics { heading() })
                    Text(stringResource(when {
                        available -> R.string.schedule_empty_hint
                        hasModes -> R.string.schedule_needs_regular
                        else -> R.string.schedule_needs_mode
                    }), color = Fog)
                }
                PuckLandscape(daylight = true)
            }
        }
        val action = when {
            available -> actionLabel(R.string.sched_new_schedule)
            hasModes -> stringResource(R.string.schedule_manage_modes)
            else -> stringResource(R.string.schedule_create_mode)
        }
        PuckButton(action, onClick, modifier = Modifier.testTag(TestTags.Schedules.ADD), enabled = canContinue)
    }
}

@Composable
fun ScheduleCard(
    schedule: Schedule,
    modes: List<Mode>,
    scheduleState: ScheduleState,
    isInTimeRange: Boolean,
    onActivate: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onLinkTags: (() -> Unit)? = null,
    now: Long? = null,
    skipped: Set<Long> = emptySet(),
    heldEnd: Long? = null,
    onNext: ((Long, Boolean) -> Unit)? = null
) {
    val active = scheduleState == ScheduleState.ACTIVE
    val linked = schedule.linkedModeIds.mapNotNull { id -> modes.find { it.id == id } }
    val groups = remember(schedule) { schedule.dayGroups() }
    val accent = if (active) Lime else Amber
    Surface(
        modifier = Modifier.fillMaxWidth().testTag(TestTags.Schedules.card(schedule.id)),
        shape = RoundedCornerShape(24.dp), color = Panel,
        border = if (active) BorderStroke(1.dp, Lime.copy(alpha = .6f)) else null
    ) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
            AdaptiveRow(modifier = Modifier.fillMaxWidth(), spacing = 4.dp, main = {
                Text(schedule.name, color = Cream, fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 27.sp,
                    modifier = Modifier.semantics { heading() })
            }, trailing = {
                Row {
                    IconButton(onClick = onEdit, modifier = Modifier.testTag(TestTags.Schedules.edit(schedule.id))) {
                        Icon(Icons.Default.Edit, actionLabel(R.string.modes_edit), Modifier.size(20.dp), tint = Cream)
                    }
                    IconButton(onClick = onDelete, modifier = Modifier.testTag(TestTags.Schedules.delete(schedule.id))) {
                        Icon(Icons.Default.DeleteOutline, actionLabel(R.string.modes_delete), Modifier.size(21.dp), tint = Fog)
                    }
                }
            })
            if (scheduleState != ScheduleState.NONE) {
                Row(Modifier.padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Box(Modifier.size(7.dp).background(accent, CircleShape))
                    Text(actionLabel(if (active) R.string.home_active else R.string.sched_deactivated),
                        color = accent, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
            }
            groups.forEach { (range, days) ->
                AdaptiveRow(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), minMainWidth = 114.dp,
                    spacing = 6.dp, main = {
                        Text(daysLabel(days), color = Fog, fontSize = 15.sp, lineHeight = 20.sp)
                    }, trailing = {
                        Text(timeLabel(range), color = Cream, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    })
            }
            if (!schedule.hasEndTime) {
                Text(stringResource(R.string.schedule_no_end), fontSize = 14.sp, color = Fog)
            }
            if (now != null && linked.isNotEmpty()) {
                transitionLabel(schedule, active, now, skipped, heldEnd)?.let { label ->
                    Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Schedule, null, Modifier.size(17.dp), tint = Lime)
                        Text(label, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, color = Lime)
                    }
                }
                val next = schedule.nextStart(now)
                if (onNext != null && next != null) {
                    val skip = ScheduleClock.localDate(next, TimeZone.getDefault()).toEpochDay() !in skipped
                    if (!skip) Text(stringResource(R.string.plan_skipped, startDescription(next)),
                        color = Amber, fontSize = 14.sp, lineHeight = 20.sp,
                        modifier = Modifier.padding(top = 6.dp))
                    TextButton(onClick = { onNext(next, skip) },
                        contentPadding = PaddingValues(horizontal = 4.dp),
                        modifier = Modifier.heightIn(min = 48.dp).testTag("schedule:next:" + schedule.id)) {
                        Icon(if (skip) Icons.Default.SkipNext else Icons.Default.Restore,
                            null, tint = Lime, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(if (skip) R.string.plan_skip else R.string.plan_undo), color = Lime)
                    }
                }
            }
            HorizontalDivider(Modifier.padding(top = 16.dp, bottom = 4.dp), color = Line.copy(alpha = .65f))
            AdaptiveRow(modifier = Modifier.fillMaxWidth(), spacing = 6.dp, main = {
                Row(Modifier.heightIn(min = 46.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Tune, null, Modifier.size(19.dp), tint = Fog)
                    Text(if (linked.isEmpty()) actionLabel(R.string.sched_no_modes_linked)
                        else linked.joinToString(", ") { it.name }, fontSize = 15.sp, lineHeight = 20.sp,
                        color = if (linked.isEmpty()) Amber else Cream)
                }
            }, trailing = {
                if (onLinkTags != null && linked.isNotEmpty()) {
                    TextButton(onClick = onLinkTags, modifier = Modifier.testTag(TestTags.Schedules.linkTags(schedule.id))) {
                        Icon(Icons.Default.Nfc, null, Modifier.size(16.dp), tint = Lime)
                        Spacer(Modifier.width(6.dp))
                        Text(actionLabel(R.string.sched_tags), color = Lime)
                    }
                }
            })
            if (isInTimeRange && !active && linked.isNotEmpty()) {
                PuckButton(actionLabel(R.string.modes_activate), onActivate)
            }
        }
    }
}

/**
 * Add tags to every mode this schedule switches on.
 *
 * A schedule has no tag of its own — it activates modes, and tags unlock modes.
 * Rather than invent a second relationship for the same idea, this writes
 * straight into the linked modes, which is what the user means by "unlock this
 * schedule". It only ever adds, so it cannot silently strip a tag that a mode
 * was relying on, and it lives on the card rather than in the editor because it
 * edits modes, not the schedule, and must not ride on the editor's save.
 */
@Composable
private fun ScheduleTagsDialog(
    schedule: Schedule,
    modes: List<Mode>,
    tags: List<NfcTag>,
    onDismiss: () -> Unit,
    onConfirm: (Set<String>) -> Unit
) {
    val linkedModes = modes.filter { it.id in schedule.linkedModeIds }
    val dedicated = modes.filter { it.tapToToggle }.flatMap { it.effectiveNfcTagIds }.toSet()
    val available = tags.filterNot { it.id in dedicated }
    var selected by rememberSaveable(schedule.id) { mutableStateOf(emptySet<String>()) }
    val additions = selected.intersect(available.map { it.id }.toSet())

    GuardianDialog(
        title = stringResource(R.string.sched_unlock_tags),
        message = if (linkedModes.isEmpty()) {
            stringResource(R.string.sched_this_schedule_has_no_modes)
        } else {
            stringResource(R.string.sched_adds_to, linkedModes.joinToString(", ") { it.name })
        },
        detail = stringResource(R.string.sched_tags_are_linked_to_modes),
        kind = DialogKind.Edit,
        confirmLabel = stringResource(R.string.sched_add),
        onConfirm = { onConfirm(additions) },
        confirmEnabled = additions.isNotEmpty() && linkedModes.isNotEmpty(),
        confirmModifier = Modifier.testTag(TestTags.Schedules.TAGS_SAVE),
        dismissLabel = stringResource(R.string.home_cancel),
        onDismiss = onDismiss,
        dismissModifier = Modifier.testTag(TestTags.Schedules.TAGS_CANCEL)
    ) {
        if (linkedModes.isNotEmpty()) {
            Column(
                Modifier
                    .heightIn(max = 260.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (available.size < tags.size) {
                    Text(stringResource(R.string.schedule_puck_tags), color = Fog, fontSize = 14.sp)
                }
                available.forEach { tag ->
                    SelectableOption(
                        label = tag.name,
                        selected = tag.id in selected,
                        onSelect = {
                            selected = if (tag.id in selected) selected - tag.id
                            else selected + tag.id
                        },
                        modifier = Modifier.testTag(TestTags.Schedules.tagOption(tag.id))
                    )
                }
            }
        }
    }
}

/** Full weekday name in the user's language, upper-cased to match the UI. */
fun getDayName(day: Int): String {
    val locale = Locale.getDefault()
    return DayOfWeek.of(day).getDisplayName(TextStyle.FULL, locale).uppercase(locale)
}

/** Short weekday name ("MON", "LUN", "月") in the user's language. */
fun getShortDayName(day: Int): String {
    val locale = Locale.getDefault()
    return DayOfWeek.of(day).getDisplayName(TextStyle.SHORT, locale).uppercase(locale)
}
