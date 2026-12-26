package com.andebugulin.nfcguard.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.BlockDecider
import com.andebugulin.nfcguard.BlockMode
import com.andebugulin.nfcguard.Mode
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.ScheduleClock
import com.andebugulin.nfcguard.ui.GrassPalette.Amber
import com.andebugulin.nfcguard.ui.GrassPalette.Cream
import com.andebugulin.nfcguard.ui.GrassPalette.Fog
import com.andebugulin.nfcguard.ui.GrassPalette.Lime
import com.andebugulin.nfcguard.ui.GrassPalette.Moss
import com.andebugulin.nfcguard.ui.GrassPalette.Night
import com.andebugulin.nfcguard.ui.GrassPalette.Panel
import com.andebugulin.nfcguard.ui.GuardianViewModel
import com.andebugulin.nfcguard.ui.Screen
import com.andebugulin.nfcguard.ui.TestTags
import com.andebugulin.nfcguard.ui.components.AdaptiveRow
import com.andebugulin.nfcguard.ui.components.ScreenHeader
import com.andebugulin.nfcguard.ui.formatDuration
import com.andebugulin.nfcguard.ui.puck.rememberReadiness
import com.andebugulin.nfcguard.ui.safety.SafeRegimeChallengeDialog
import com.andebugulin.nfcguard.ui.remainingMinutes
import com.andebugulin.nfcguard.ui.visibleClock
import java.time.Instant
import java.time.ZoneId

/** The All controls page collects navigation, active rules and recovery in one place. */
@Composable
fun HomeScreen(viewModel: GuardianViewModel, onNavigate: (Screen) -> Unit) {
    val appState by viewModel.appState.collectAsStateWithLifecycle()
    val statsLog by viewModel.statsLog.collectAsStateWithLifecycle()
    val challengeDuration by viewModel.challengeDurationSeconds.collectAsStateWithLifecycle()
    var showEmergencyDialog by remember { mutableStateOf(false) }
    var showEmergencyChallenge by remember { mutableStateOf(false) }
    var selectedTagsToDelete by remember { mutableStateOf(emptySet<String>()) }
    var showSettingsDialog by rememberSaveable { mutableStateOf(false) }
    var showBlockedApps by remember(appState.activeModes) { mutableStateOf(false) }
    val readiness = rememberReadiness(appState)
    val now by visibleClock(appState)
    val today = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate()
    val attempts = statsLog.days[today.toString()]?.attemptCount ?: 0

    Box(Modifier.fillMaxSize().background(Night).windowInsetsPadding(WindowInsets.systemBars),
        contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            ScreenHeader(stringResource(R.string.tg_controls), { onNavigate(Screen.HOME) },
                contentPadding = PaddingValues(0.dp), backLabel = stringResource(R.string.tg_back_to_puck)) {
                IconButton(onClick = { onNavigate(Screen.INFO) }) {
                    Icon(Icons.Outlined.Info, stringResource(R.string.home_info), tint = Fog)
                }
            }
            if (appState.activeModes.isNotEmpty()) {
                ActiveModes(appState, now, readiness.monitoring, onApps = { showBlockedApps = true })
            }
            if (appState.timedModeReactivations.isNotEmpty()) {
                Breaks(appState, now) { viewModel.reactivateMode(it) }
            }
            ControlGroup {
                ControlRow(stringResource(R.string.home_modes), Icons.Default.Tune, TestTags.Home.NAV_MODES,
                    pluralStringResource(R.plurals.home_modes_created, appState.modes.size, appState.modes.size)
                ) { onNavigate(Screen.MODES) }
                RowDivider()
                ControlRow(stringResource(R.string.home_schedules), Icons.Default.Schedule, TestTags.Home.NAV_SCHEDULES,
                    pluralStringResource(R.plurals.home_schedules_configured, appState.schedules.size, appState.schedules.size)
                ) { onNavigate(Screen.SCHEDULES) }
                RowDivider()
                ControlRow(stringResource(R.string.home_nfc_tags), Icons.Default.Nfc, TestTags.Home.NAV_NFC_TAGS,
                    pluralStringResource(R.plurals.home_tags_registered, appState.nfcTags.size, appState.nfcTags.size)
                ) { onNavigate(Screen.NFC_TAGS) }
                RowDivider()
                ControlRow(stringResource(R.string.stats_title), Icons.Default.BarChart, TestTags.Home.NAV_STATS,
                    stringResource(R.string.home_stats_today, attempts)
                ) { onNavigate(Screen.STATS) }
            }
            ControlGroup {
                ControlRow(stringResource(R.string.home_settings_permissions), Icons.Default.Settings, TestTags.Home.SETTINGS,
                    if (!readiness.permissions) stringResource(R.string.tg_permissions_hint) else null,
                    if (readiness.permissions) Lime else Amber
                ) { showSettingsDialog = true }
                RowDivider()
                ControlRow(stringResource(R.string.home_recover_access), Icons.Default.LockOpen,
                    TestTags.Home.EMERGENCY_RESET) { showEmergencyDialog = true }
            }
        }
    }

    if (showBlockedApps && appState.activeModes.isNotEmpty()) {
        BlockedAppsDialog(
            rule = BlockDecider.ruleFor(appState),
            previewMode = if (readiness.monitoring) null else stringResource(R.string.tg_focus_requested),
            onDismiss = { showBlockedApps = false }
        )
    }

    // Recovery. One screen states the outcome and takes the (optional) tag
    // selection; the challenge comes after, so the user knows what they are
    // waiting for instead of meeting a countdown they have never seen.
    if (showEmergencyDialog) {
        RecoverAccessDialog(
            activeModeCount = appState.activeModes.size,
            nfcTags = appState.nfcTags,
            selectedTags = selectedTagsToDelete,
            onTagToggle = { tagId ->
                selectedTagsToDelete = if (selectedTagsToDelete.contains(tagId)) {
                    selectedTagsToDelete - tagId
                } else {
                    selectedTagsToDelete + tagId
                }
            },
            onDismiss = {
                showEmergencyDialog = false
                selectedTagsToDelete = emptySet()
            },
            onConfirm = {
                showEmergencyDialog = false
                if (appState.activeModes.isNotEmpty()) {
                    showEmergencyChallenge = true
                } else {
                    // Nothing is being bypassed, so there is nothing to gate.
                    applyRecovery(viewModel, appState.activeModes, selectedTagsToDelete)
                    selectedTagsToDelete = emptySet()
                }
            }
        )
    }

    if (showEmergencyChallenge) {
        SafeRegimeChallengeDialog(
            actionDescription = recoveryOutcome(
                appState.activeModes.size,
                selectedTagsToDelete.size
            ),
            totalDurationSeconds = challengeDuration,
            onComplete = {
                showEmergencyChallenge = false
                applyRecovery(viewModel, appState.activeModes, selectedTagsToDelete)
                selectedTagsToDelete = emptySet()
            },
            onCancel = {
                showEmergencyChallenge = false
                selectedTagsToDelete = emptySet()
            }
        )
    }

    if (showSettingsDialog) {
        SettingsDialog(
            viewModel = viewModel,
            appState = appState,
            onDismiss = { showSettingsDialog = false }
        )
    }
}

@Composable
private fun ControlGroup(content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = RoundedCornerShape(24.dp), color = Panel, modifier = Modifier.fillMaxWidth()) {
        Column(content = content)
    }
}

@Composable
private fun RowDivider() {
    HorizontalDivider(Modifier.padding(start = 68.dp, end = 18.dp), color = Moss)
}

@Composable
private fun ControlRow(title: String, icon: ImageVector, tag: String, detail: String? = null,
                       color: Color = Lime, onClick: () -> Unit) {
    Surface(onClick = onClick, color = Panel, modifier = Modifier.fillMaxWidth().testTag(tag)) {
        Row(Modifier.heightIn(min = 68.dp).padding(16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(40.dp).background(Moss, CircleShape), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = color, modifier = Modifier.size(22.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(title, color = Cream, fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.Bold)
                if (detail != null) {
                    Spacer(Modifier.height(3.dp))
                    Text(detail, color = if (color == Amber) Amber else Fog, fontSize = 14.sp, lineHeight = 19.sp)
                }
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Fog)
        }
    }
}

@Composable
private fun ActiveModes(state: AppState, now: Long, monitoring: Boolean, onApps: () -> Unit) {
    val rule = BlockDecider.ruleFor(state)
    val active = state.modes.filter { it.id in state.activeModes }
    val manual = active.count { it.id in state.manuallyActivatedModes }
    val moment = ScheduleClock.momentOf(now)
    val scheduled = active.count {
        it.id !in state.manuallyActivatedModes && ScheduleClock.modeHeldUntil(state, it.id, moment) != null
    }
    val total = pluralStringResource(R.plurals.home_modes_active, active.size, active.size)
    val heading = if (manual > 0 && scheduled > 0 && manual + scheduled == active.size) {
        stringResource(R.string.home_modes_active_breakdown, total,
            pluralStringResource(R.plurals.home_manual_count, manual, manual),
            pluralStringResource(R.plurals.home_scheduled_count, scheduled, scheduled))
    } else total
    val counts = when {
        !monitoring -> R.plurals.tg_apps_selected
        rule.blockMode == BlockMode.ALLOW_SELECTED -> R.plurals.home_apps_allowed
        else -> R.plurals.home_apps_blocked
    }
    Surface(onClick = onApps, modifier = Modifier.fillMaxWidth().testTag("tg_active_modes"),
        color = Moss, shape = RoundedCornerShape(24.dp)) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (monitoring) heading else stringResource(R.string.tg_focus_requested),
                fontSize = 13.sp, color = if (monitoring) Lime else Amber, fontWeight = FontWeight.Bold)
            for (mode in active) {
                Column {
                    Text(mode.name, color = Cream, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text(modeSource(state, mode, now), color = Fog, fontSize = 13.sp, lineHeight = 18.sp)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Apps, null, tint = Lime, modifier = Modifier.size(20.dp))
                Text(pluralStringResource(counts, rule.apps.size, rule.apps.size), color = Cream,
                    fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f).padding(start = 10.dp))
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(R.string.home_show_apps), tint = Lime)
            }
        }
    }
}

@Composable
private fun modeSource(state: AppState, mode: Mode, now: Long): String {
    val manual = mode.id in state.manuallyActivatedModes
    val deadline = state.timedModeDeactivations[mode.id]
    if (deadline != null) {
        val end = Instant.ofEpochMilli(deadline).atZone(ZoneId.systemDefault()).toLocalTime()
        val prefix = stringResource(if (manual) R.string.home_manual else R.string.home_active)
        return stringResource(R.string.home_timed_label, prefix, formatDuration(remainingMinutes(deadline, now)),
            ScheduleClock.format(end.hour * 60 + end.minute))
    }
    if (mode.tapToToggle) return stringResource(R.string.tg_mode_end_with_puck)
    if (manual) return stringResource(R.string.home_manual_nfc_to_unlock)
    val until = ScheduleClock.modeHeldUntil(state, mode.id, ScheduleClock.momentOf(now))
    return if (until == null) stringResource(R.string.home_tap_nfc_to_unlock)
        else stringResource(R.string.home_by_schedule_until, ScheduleClock.format(until))
}

@Composable
private fun Breaks(state: AppState, now: Long, onResume: (String) -> Unit) {
    ControlGroup {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.home_temporarily_unlocked), color = Amber,
                fontWeight = FontWeight.Bold, fontSize = 13.sp)
            for ((id, end) in state.timedModeReactivations) {
                val mode = state.modes.firstOrNull { it.id == id } ?: continue
                AdaptiveRow(modifier = Modifier.fillMaxWidth(), main = {
                    Column {
                        Text(mode.name, color = Cream, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Text(stringResource(R.string.home_remaining, formatDuration(remainingMinutes(end, now))), color = Fog,
                            fontSize = 13.sp, lineHeight = 18.sp)
                    }
                }, trailing = {
                    TextButton(onClick = { onResume(id) }) { Text(stringResource(R.string.home_re_enable), color = Amber) }
                })
            }
        }
    }
}
