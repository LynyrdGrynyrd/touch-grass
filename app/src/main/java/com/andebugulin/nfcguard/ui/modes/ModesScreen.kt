package com.andebugulin.nfcguard.ui.modes

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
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
import com.andebugulin.nfcguard.ActivationResult
import com.andebugulin.nfcguard.BlockDecider
import com.andebugulin.nfcguard.BlockMode
import com.andebugulin.nfcguard.Mode
import com.andebugulin.nfcguard.NfcTag
import com.andebugulin.nfcguard.R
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
import com.andebugulin.nfcguard.ui.remainingMinutes
import com.andebugulin.nfcguard.ui.visibleClock
import com.andebugulin.nfcguard.ui.GuardianViewModel
import com.andebugulin.nfcguard.ui.TestTags
import com.andebugulin.nfcguard.ui.components.AdaptiveRow
import com.andebugulin.nfcguard.ui.components.ScreenHeader
import com.andebugulin.nfcguard.ui.formatDuration
import com.andebugulin.nfcguard.ui.home.BlockedAppsDialog
import com.andebugulin.nfcguard.ui.puck.PuckButton
import com.andebugulin.nfcguard.ui.puck.PuckLandscape
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModesScreen(
    viewModel: GuardianViewModel,
    onBack: () -> Unit,
    // Passed through to the editor so a tag can be registered mid-edit.
    // Nullable so the per-screen Robolectric tests can compose this without
    // standing up the Activity's NFC plumbing.
    scannedNfcTagId: MutableState<String?>? = null,
    nfcRegistrationMode: MutableState<Boolean>? = null
) {
    val context = LocalContext.current
    val appState by viewModel.appState.collectAsState()
    var showAddDialog by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    var choosingRitual by rememberSaveable { mutableStateOf(false) }
    var ritual by rememberSaveable { mutableStateOf<RitualPreset?>(null) }
    if (choosingRitual) {
        val choice = ritual
        if (choice == null) {
            RitualPicker(onBack = { choosingRitual = false }, onPick = { ritual = it })
        } else {
            RitualEditor(choice, appState, onBack = { ritual = null }, onCreate = { draft, onResult ->
                viewModel.addRitual(draft) { saved ->
                    onResult(saved)
                    if (saved) {
                        ritual = null
                        choosingRitual = false
                        listState.requestScrollToItem(viewModel.appState.value.modes.size)
                    }
                }
            })
        }
        return
    }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var newName by rememberSaveable { mutableStateOf<String?>(null) }
    fun closeEditor() {
        selectedId = null
        newName = null
    }
    var showDeleteDialog by remember { mutableStateOf<Mode?>(null) }
    var showActivationOptionsDialog by remember { mutableStateOf<Mode?>(null) }

    // A schedule, widget or NFC tap may start a mode while its editor
    // or confirmation dialog is visible. Never keep editing a running mode.
    val locked = appState.activeModes + appState.timedModeReactivations.keys
    LaunchedEffect(locked) {
        if (selectedId in locked) closeEditor()
        if (showDeleteDialog?.id in locked) showDeleteDialog = null
        if (showActivationOptionsDialog?.id in locked) showActivationOptionsDialog = null
    }
    val editing = selectedId?.let { id ->
        newName?.let { Mode(id, it, emptyList()) } ?: appState.modes.find { it.id == id }
    }
    if (editing != null && editing.id !in locked) {
        BackHandler(onBack = ::closeEditor)
        key(editing.id) {
            val mode = editing
            ModeEditorScreen(
                mode = mode,
                availableNfcTags = appState.nfcTags,
                allModes = appState.modes,
                isScheduled = appState.schedules.any { mode.id in it.linkedModeIds },
                onBack = ::closeEditor,
                onSave = { draft ->
                    with(draft) {
                        if (newName != null) {
                            viewModel.addMode(name, blockedApps, blockMode, nfcTagIds, tagUnlockLimits,
                                tapToToggle, intention, gentle)
                        } else {
                            viewModel.updateMode(id, name, blockedApps, blockMode, nfcTagIds, tagUnlockLimits,
                                tapToToggle, intention, gentle)
                        }
                    }
                    closeEditor()
                },
                scannedNfcTagId = scannedNfcTagId,
                nfcRegistrationMode = nfcRegistrationMode,
                onRegisterTag = viewModel::addNfcTag
            )
        }
        return
    }

    val now by visibleClock(appState)

    // FIX #2: Snackbar for block mode conflict feedback
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    Scaffold(
        snackbarHost = {
            SnackbarHost(hostState = snackbarHostState) { data ->
                Snackbar(
                    snackbarData = data,
                    containerColor = GuardianTheme.ErrorDark,
                    contentColor = GuardianTheme.ErrorText,
                    shape = RoundedCornerShape(16.dp)
                )
            }
        },
        containerColor = GuardianTheme.BackgroundPrimary
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .background(Night)
        ) {
            Column(Modifier.align(Alignment.TopCenter).widthIn(max = 560.dp).fillMaxSize()) {
                ScreenHeader(title = stringResource(R.string.home_modes), onBack = onBack) {
                    if (appState.modes.isNotEmpty()) {
                        TextButton(
                            onClick = { showAddDialog = true },
                            modifier = Modifier.testTag(TestTags.Modes.ADD).heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.Add, null, tint = Lime)
                            Spacer(Modifier.width(4.dp))
                            Text(actionLabel(R.string.modes_new_mode), color = Cream, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                if (appState.modes.isEmpty()) {
                    Column(
                        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Surface(shape = RoundedCornerShape(28.dp), color = Panel) {
                            Column {
                                Column(Modifier.padding(22.dp, 22.dp, 22.dp, 6.dp)) {
                                    Text(stringResource(R.string.mode_empty_title), color = Cream, fontSize = 30.sp,
                                        lineHeight = 35.sp, fontWeight = FontWeight.Black)
                                    Spacer(Modifier.height(10.dp))
                                    Text(stringResource(R.string.mode_empty_detail), color = Fog, fontSize = 17.sp, lineHeight = 23.sp)
                                }
                                PuckLandscape(daylight = false)
                            }
                        }
                        PuckButton(actionLabel(R.string.modes_create_mode), { showAddDialog = true },
                            modifier = Modifier.testTag(TestTags.Modes.ADD))
                        RitualLink { choosingRitual = true }
                    }
                } else {
                    LazyColumn(
                        Modifier.fillMaxSize(), state = listState,
                        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        item { RitualLink { choosingRitual = true } }
                        items(appState.modes, key = { it.id }) { mode ->
                            // Compute schedule end time for this mode
                            val scheduleEndStr = ScheduleClock.modeHeldUntil(
                                appState, mode.id, ScheduleClock.momentOf(now)
                            )?.let(ScheduleClock::format)

                            ModeCard(
                                mode = mode,
                                isActive = appState.activeModes.contains(mode.id),
                                isPaused = appState.timedModeReactivations.containsKey(mode.id),
                                isManual = appState.manuallyActivatedModes.contains(mode.id),
                                timedUntil = appState.timedModeDeactivations[mode.id],
                                pausedUntil = appState.timedModeReactivations[mode.id],
                                now = now,
                                nfcTags = appState.nfcTags.filter { it.id in mode.effectiveNfcTagIds },
                                scheduleEndTime = scheduleEndStr,
                                onActivate = {
                                    showActivationOptionsDialog = mode
                                },
                                onEdit = { selectedId = mode.id },
                                onDelete = { showDeleteDialog = mode },
                                onUnpause = { viewModel.reactivateMode(mode.id) }
                            )
                        }

                    }
                }
            }
        }
    }

    if (showAddDialog) {
        ModeNameDialog(
            existingNames = appState.modes.map { it.name },  // FIX #6
            onDismiss = { showAddDialog = false }
        ) { name ->
            showAddDialog = false
            newName = name
            selectedId = java.util.UUID.randomUUID().toString()
        }
    }

    showDeleteDialog?.takeUnless { it.id in locked }?.let { mode ->
        // FIX #9: Find linked schedules to warn user
        val linkedSchedules = appState.schedules.filter { it.linkedModeIds.contains(mode.id) }

        AlertDialog(
            onDismissRequest = { showDeleteDialog = null },
            containerColor = GuardianTheme.ButtonSecondary,
            tonalElevation = 0.dp,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.border(
                width = GuardianTheme.DialogBorderWidth,
                color = GuardianTheme.DialogBorderDelete,
                shape = RoundedCornerShape(16.dp)
            ),
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        Icons.Default.Warning,
                        contentDescription = null,
                        tint = GuardianTheme.Error,
                        modifier = Modifier.size(24.dp)
                    )
                    Text(
                        stringResource(R.string.modes_delete_mode),
                        fontWeight = FontWeight.Black,
                        letterSpacing = 2.sp,
                        color = GuardianTheme.TextPrimary
                    )
                }
            },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = GuardianTheme.BackgroundSurface
                    ) {
                        Column(Modifier.padding(16.dp)) {
                            Text(
                                mode.name.uppercase(),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = GuardianTheme.TextPrimary,
                                letterSpacing = 1.sp
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                pluralStringResource(R.plurals.modes_app_count, mode.blockedApps.size, mode.blockedApps.size),
                                fontSize = 11.sp,
                                color = GuardianTheme.TextSecondary,
                                letterSpacing = 0.5.sp
                            )
                        }
                    }

                    // FIX #9: Warn about linked schedules
                    if (linkedSchedules.isNotEmpty()) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            color = GuardianTheme.WarningBackground
                        ) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    stringResource(R.string.modes_linked_schedules_affected),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Black,
                                    color = GuardianTheme.Warning,
                                    letterSpacing = 1.sp
                                )
                                linkedSchedules.forEach { sched ->
                                    val remainingModes = sched.linkedModeIds.count { it != mode.id }
                                    Text(
                                        pluralStringResource(R.plurals.modes_schedule_remaining_modes, remainingModes, sched.name.uppercase(), remainingModes),
                                        fontSize = 11.sp,
                                        color = GuardianTheme.Warning,
                                        letterSpacing = 0.5.sp
                                    )
                                }
                            }
                        }
                    }

                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = GuardianTheme.ErrorDark
                    ) {
                        Text(
                            stringResource(R.string.modes_this_action_cannot_be_undone),
                            fontSize = 12.sp,
                            color = GuardianTheme.ErrorText,
                            letterSpacing = 0.5.sp,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteMode(mode.id)
                        showDeleteDialog = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = GuardianTheme.Error,
                        contentColor = GuardianTheme.ButtonSecondaryText
                    ),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.testTag(TestTags.Modes.DELETE_CONFIRM)
                ) {
                    Text(
                        stringResource(R.string.modes_delete),
                        fontWeight = FontWeight.Black,
                        letterSpacing = 1.sp
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showDeleteDialog = null },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = GuardianTheme.TextSecondary
                    )
                ) {
                    Text(stringResource(R.string.home_cancel), letterSpacing = 1.sp)
                }
            },
        )
    }

    // Activation Options Dialog (Feature 3)
    showActivationOptionsDialog?.takeUnless { it.id in locked }?.let { mode ->
        ActivationOptionsDialog(
            mode = mode,
            hasLinkedSchedules = run {
                val moment = ScheduleClock.momentOf(System.currentTimeMillis())
                // A schedule will deactivate this mode if one of its end
                // alarms is still ahead today.
                appState.schedules.any { schedule ->
                    mode.id in schedule.linkedModeIds && ScheduleClock.hasEndAhead(schedule, moment)
                }
            },
            onDismiss = { showActivationOptionsDialog = null },
            onActivate = { timedUntilMillis ->
                showActivationOptionsDialog = null
                val result = viewModel.activateMode(mode.id, timedUntilMillis)
                if (result == ActivationResult.BLOCK_MODE_CONFLICT) {
                    scope.launch {
                        snackbarHostState.showSnackbar(
                            context.getString(BLOCK_MODE_CONFLICT_MESSAGE)
                        )
                    }
                }
            }
        )
    }

}

@Composable
fun ModeCard(
    mode: Mode,
    isActive: Boolean,
    isPaused: Boolean = false,
    isManual: Boolean = false,
    timedUntil: Long? = null,
    pausedUntil: Long? = null,
    now: Long = System.currentTimeMillis(),
    nfcTags: List<NfcTag>,
    scheduleEndTime: String? = null,
    onActivate: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onUnpause: () -> Unit
) {
    var preview by remember(mode.id) { mutableStateOf(false) }
    val accent = if (isPaused) Amber else Lime
    val count = mode.blockedApps.distinct().size
    val summary = if (mode.blockMode == BlockMode.BLOCK_SELECTED) R.plurals.mode_block_summary
        else R.plurals.mode_allow_summary
    val tagNames = buildList {
        addAll(nfcTags.map { it.name })
        if ("ANY" in mode.effectiveNfcTagIds || (mode.effectiveNfcTagIds.isEmpty() && !mode.tapToToggle)) {
            add(stringResource(R.string.mode_any_tag))
        }
    }.joinToString(", ")
    val lockLabel = when {
        mode.tapToToggle && tagNames.isNotEmpty() -> stringResource(R.string.mode_toggle_tag, tagNames)
        tagNames.isEmpty() -> stringResource(R.string.tg_review_puck)
        else -> tagNames
    }

    Surface(
        modifier = Modifier.fillMaxWidth().testTag(TestTags.Modes.card(mode.id)),
        shape = RoundedCornerShape(24.dp),
        color = Panel,
        border = if (isActive || isPaused) BorderStroke(1.dp, accent.copy(alpha = .55f)) else null
    ) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
            AdaptiveRow(
                modifier = Modifier.fillMaxWidth(),
                spacing = 6.dp,
                main = {
                    Text(
                        mode.name, color = Cream, fontWeight = FontWeight.Bold,
                        fontSize = 22.sp, lineHeight = 27.sp, modifier = Modifier.semantics { heading() }
                    )
                },
                trailing = {
                    if (isActive || isPaused) {
                        Row(
                            Modifier.background(accent.copy(alpha = .1f), CircleShape).padding(12.dp, 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            Box(Modifier.size(7.dp).background(accent, CircleShape))
                            Text(stringResource(if (isActive) R.string.home_active else R.string.modes_paused),
                                color = accent, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                    } else {
                        Row {
                            IconButton(onClick = onEdit, modifier = Modifier.testTag(TestTags.Modes.edit(mode.id))) {
                                Icon(Icons.Default.Edit, actionLabel(R.string.modes_edit), Modifier.size(20.dp), tint = Cream)
                            }
                            IconButton(onClick = onDelete, modifier = Modifier.testTag(TestTags.Modes.delete(mode.id))) {
                                Icon(Icons.Default.DeleteOutline, actionLabel(R.string.modes_delete), Modifier.size(21.dp), tint = Fog)
                            }
                        }
                    }
                }
            )
            if (mode.gentle && mode.blockMode == BlockMode.BLOCK_SELECTED) {
                Row(
                    Modifier.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Default.Spa, null, Modifier.size(17.dp), tint = Lime)
                    Text(stringResource(R.string.mode_gentle_summary), color = Lime, fontSize = 14.sp, lineHeight = 19.sp)
                }
            }
            Row(
                Modifier.padding(top = 4.dp, bottom = 14.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.Nfc, null, Modifier.size(17.dp), tint = Fog)
                Text(lockLabel, color = Fog, fontSize = 14.sp, lineHeight = 19.sp)
            }
            if (isActive || isPaused) {
                val status = when {
                    isPaused && pausedUntil != null -> stringResource(R.string.home_remaining,
                        formatDuration(remainingMinutes(pausedUntil, now)))
                    isPaused -> stringResource(R.string.modes_paused_permanently)
                    timedUntil != null -> {
                        val end = java.util.Calendar.getInstance().apply { timeInMillis = timedUntil }
                        val until = ScheduleClock.format(end.get(java.util.Calendar.HOUR_OF_DAY) * 60 + end.get(java.util.Calendar.MINUTE))
                        val prefix = stringResource(if (isManual) R.string.home_manual else R.string.home_active)
                        stringResource(R.string.home_timed_label, prefix, formatDuration(remainingMinutes(timedUntil, now)), until)
                    }
                    mode.tapToToggle -> stringResource(R.string.tg_mode_end_with_puck)
                    isManual -> stringResource(R.string.mode_end_manually)
                    scheduleEndTime != null -> stringResource(R.string.home_by_schedule_until, scheduleEndTime)
                    else -> stringResource(R.string.home_tap_nfc_to_unlock)
                }
                Row(
                    Modifier.padding(bottom = 14.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val icon = when {
                        isPaused -> Icons.Default.LockOpen
                        timedUntil != null -> Icons.Default.Timer
                        isManual || mode.tapToToggle || scheduleEndTime == null -> Icons.Default.TouchApp
                        else -> Icons.Default.Schedule
                    }
                    Icon(icon, null, Modifier.size(17.dp), tint = accent)
                    Text(status, color = accent, fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            HorizontalDivider(color = Line.copy(alpha = .65f))
            AdaptiveRow(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                minMainWidth = 154.dp, spacing = 6.dp,
                main = {
                    Surface(
                        color = Panel,
                        shape = RoundedCornerShape(12.dp),
                        onClick = { preview = true },
                        modifier = Modifier.testTag("mode:apps:${mode.id}")
                    ) {
                        Row(
                            Modifier.heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.Apps, null, Modifier.size(19.dp), tint = Lime)
                            Text(pluralStringResource(summary, count, count), color = Cream,
                                fontWeight = FontWeight.Medium, fontSize = 15.sp, lineHeight = 20.sp,
                                modifier = Modifier.weight(1f, fill = false))
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(20.dp), tint = Fog)
                        }
                    }
                },
                trailing = {
                    if (!isActive) {
                        Button(
                            onClick = if (isPaused) onUnpause else onActivate,
                            modifier = Modifier.heightIn(min = 48.dp).testTag(
                                if (isPaused) "mode:resume:${mode.id}" else TestTags.Modes.activate(mode.id)
                            ),
                            colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Night),
                            shape = RoundedCornerShape(16.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
                        ) {
                            Icon(Icons.Default.PlayArrow, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (isPaused) stringResource(R.string.mode_resume) else actionLabel(R.string.modes_activate),
                                fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            )
        }
    }
    if (preview) BlockedAppsDialog(BlockDecider.ruleFor(listOf(mode)), previewMode = mode.name) { preview = false }
}

/** Keep translated action labels intact. The original English resources are in capitals. */
@Composable
internal fun actionLabel(@androidx.annotation.StringRes id: Int): String {
    val label = stringResource(id)
    return if (androidx.compose.ui.platform.LocalConfiguration.current.locales[0].language == "en") {
        label.lowercase().replaceFirstChar { it.titlecase() }
    } else label
}
