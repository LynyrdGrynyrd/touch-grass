package com.andebugulin.nfcguard.ui.puck

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.FirstTimer
import com.andebugulin.nfcguard.BlockDecider
import com.andebugulin.nfcguard.BlockMode
import com.andebugulin.nfcguard.Mode
import com.andebugulin.nfcguard.PuckEligibility
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.StatsLog
import com.andebugulin.nfcguard.data.Permissions
import com.andebugulin.nfcguard.ui.rememberPermissionRefresh
import com.andebugulin.nfcguard.service.BlockerService
import com.andebugulin.nfcguard.ui.GrassPalette.Amber
import com.andebugulin.nfcguard.ui.GrassPalette.Cream
import com.andebugulin.nfcguard.ui.GrassPalette.Fog
import com.andebugulin.nfcguard.ui.GrassPalette.Lime
import com.andebugulin.nfcguard.ui.GrassPalette.Line
import com.andebugulin.nfcguard.ui.GrassPalette.Night
import com.andebugulin.nfcguard.ui.GrassPalette.Panel
import com.andebugulin.nfcguard.ui.TestTags
import com.andebugulin.nfcguard.ui.home.BlockedAppsDialog
import com.andebugulin.nfcguard.ui.visibleClock
import com.andebugulin.nfcguard.ui.remainingMinutes
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal data class TimerSummary(val name: String, val minutesLeft: Int, val hasLinkedSticker: Boolean = false)

internal data class Readiness(val permissions: Boolean, val monitoring: Boolean, val idle: Boolean = true)

@Composable
internal fun rememberReadiness(state: AppState): Readiness {
    val context = LocalContext.current
    val status by BlockerService.enforcement.collectAsStateWithLifecycle()
    val idle by BlockerService.idle.collectAsStateWithLifecycle()
    val probe by rememberPermissionRefresh()
    val granted = remember(context, probe) { Permissions.allEssentialGranted(context) }
    val expected = remember(state) { state.expectedRules() }
    return Readiness(granted, granted && !idle && status == expected, idle && status == null)
}

@Composable
internal fun PuckHome(
    state: AppState,
    log: StatsLog,
    finish: SessionFinish? = null,
    onDone: () -> Unit = {},
    onSetup: () -> Unit,
    onTryTimer: () -> Unit,
    onModes: () -> Unit,
    onStats: () -> Unit,
    onSettings: () -> Unit,
    onRecover: (() -> Unit)? = null,
    onPractice: (() -> Unit)? = null,
    onControls: () -> Unit
) {
    val mode = remember(state) {
        val paired = state.modes.filter { it.tapToToggle && PuckEligibility.issue(state, it) == null }
        paired.filter { it.id in state.activeModes }.maxByOrNull { state.puckStartedAt[it.id] ?: 0L }
            ?: paired.firstOrNull()
    }
    val started = state.puckStartedAt[mode?.id]
    val tagId = mode?.effectiveNfcTagIds?.singleOrNull()
    val sticker = state.nfcTags.find { it.id == tagId }?.name
    val nfc = rememberNfcAvailability()
    // A timed session can outlive a change in the NFC setting.
    val timed = if (mode == null)
        state.modes.find { it.id == state.activeModes.singleOrNull() } else null
    val endsAt = state.timedModeDeactivations[timed?.id]
    val now by visibleClock(listOfNotNull(started, endsAt))
    PuckDashboard(
        mode = mode, isOn = mode?.id in state.activeModes, sticker = sticker,
        otherModes = state.modes.filter { it.id != mode?.id && it.id in state.activeModes }.map { it.name },
        needsReview = mode == null && state.modes.any { it.tapToToggle },
        elapsedMinutes = started?.takeIf { it <= now }?.let { (now - it) / 60_000L },
        readiness = rememberReadiness(state), nfc = nfc,
        onTryTimer = onTryTimer.takeIf { FirstTimer.available(state) },
        timer = if (timed != null && endsAt != null) TimerSummary(timed.name,
            remainingMinutes(endsAt, now).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            hasLinkedSticker = timed.effectiveNfcTagIds.any { it != "ANY" }) else null,
        log = log, today = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate(),
        recentBlock = { if (state.activeModes.isNotEmpty()) com.andebugulin.nfcguard.ui.home.RecentBlock(state) },
        finish = finish, onDone = onDone,
        onSetup = onSetup, onModes = onModes, onStats = onStats, onSettings = onSettings, onRecover = onRecover, onPractice = onPractice, onControls = onControls
    )
}

@Composable
internal fun PuckDashboard(
    mode: Mode?,
    isOn: Boolean,
    otherModes: List<String>,
    needsReview: Boolean,
    elapsedMinutes: Long?,
    readiness: Readiness,
    nfc: NfcAvailability,
    log: StatsLog,
    today: LocalDate,
    sticker: String? = null,
    recentBlock: @Composable () -> Unit = {},
    onTryTimer: (() -> Unit)? = null,
    timer: TimerSummary? = null,
    finish: SessionFinish? = null,
    onDone: () -> Unit = {},
    onSetup: () -> Unit,
    onModes: () -> Unit,
    onStats: () -> Unit,
    onSettings: () -> Unit,
    onRecover: (() -> Unit)? = null,
    onPractice: (() -> Unit)? = null,
    onControls: () -> Unit
) {
    Box(
        Modifier.fillMaxSize().background(Night).windowInsetsPadding(WindowInsets.systemBars),
        contentAlignment = Alignment.TopCenter
    ) {
        // Reveal the status after a timer starts or a session ends, even if
        // Home was scrolled down. Retain the reader's place on rotation.
        val scroll = key(finish?.id, timer != null) { rememberScrollState() }
        Column(
            Modifier.widthIn(max = 560.dp).fillMaxWidth().verticalScroll(scroll)
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                PuckTitle(stringResource(R.string.app_name), Modifier.weight(1f))
                val label = stringResource(R.string.tg_controls)
                val compact = LocalConfiguration.current.screenWidthDp < 360 || LocalDensity.current.fontScale > 1.2f
                TextButton(onClick = onControls, modifier = Modifier.testTag("tg_controls").heightIn(min = 48.dp)) {
                    Icon(Icons.Default.Tune, if (compact) label else null, tint = Lime, modifier = Modifier.size(20.dp))
                    if (!compact) {
                        Spacer(Modifier.width(6.dp))
                        Text(label, color = Cream, fontSize = 14.sp)
                    }
                }
            }
            if (finish != null) FinishCard(finish, onDone)
            else PuckStatus(mode, isOn, nfc, enforcing = readiness.monitoring, timer = timer,
                welcome = onTryTimer != null && nfc == NfcAvailability.UNAVAILABLE,
                elapsedMinutes = elapsedMinutes, needsReview = needsReview, otherActive = otherModes.isNotEmpty(),
                completedSessions = log.completedPuckSessions, sticker = sticker,
                checking = mode != null && !isOn && !(if (otherModes.isEmpty()) readiness.idle else readiness.monitoring))
            recentBlock()
            if (!readiness.permissions) {
                Surface(
                    onClick = onSettings,
                    modifier = Modifier.fillMaxWidth().testTag(TestTags.Home.SETTINGS),
                    shape = RoundedCornerShape(18.dp), color = Amber.copy(alpha = .1f), contentColor = Amber
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(Icons.Default.Settings, null, Modifier.size(21.dp))
                        Text(stringResource(R.string.tg_permissions_hint), Modifier.weight(1f), fontSize = 15.sp)
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
                    }
                }
            }
            if (otherModes.isNotEmpty() && (timer == null || timer.hasLinkedSticker)) {
                Surface(onClick = onControls, modifier = Modifier.fillMaxWidth(),
                    color = Panel, shape = RoundedCornerShape(18.dp)) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            val label = when {
                                !readiness.monitoring -> R.string.tg_focus_requested
                                isOn -> R.string.tg_also_active
                                else -> R.string.tg_active_modes
                            }
                            Text(stringResource(label), color = if (readiness.monitoring) Lime else Amber,
                                fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            Text(otherModes.joinToString(", "), color = Cream, fontWeight = FontWeight.Bold)
                        }
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(R.string.tg_controls), tint = Lime)
                    }
                }
            }
            if (timer == null && mode == null && !needsReview) {
                val canPair = nfc != NfcAvailability.UNAVAILABLE
                if (canPair) {
                    PuckButton(stringResource(R.string.tg_setup_puck), onSetup, modifier = Modifier.testTag("tg_setup"))
                }
                if (onTryTimer != null) {
                    val label = stringResource(R.string.first_timer_link)
                    val button = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("timer:open")
                    if (canPair) {
                        OutlinedButton(onClick = onTryTimer, modifier = button, shape = RoundedCornerShape(18.dp)) {
                            Icon(Icons.Default.Timer, null, Modifier.size(19.dp), tint = Lime)
                            Spacer(Modifier.width(10.dp))
                            Text(label, color = Lime, fontWeight = FontWeight.SemiBold)
                        }
                    } else PuckButton(label, onTryTimer, button)
                }
            }
            if (mode != null || otherModes.isNotEmpty() || log.days.isNotEmpty()) {
                TodaySummary(log, today, onStats)
            }
            val action = when {
                needsReview -> R.string.tg_review_puck
                mode == null -> R.string.tg_manage_modes
                else -> R.string.tg_edit_modes
            }
            OutlinedButton(
                onClick = onModes, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag(TestTags.Home.NAV_MODES),
                shape = RoundedCornerShape(18.dp)
            ) {
                Text(stringResource(action), color = Cream, fontWeight = FontWeight.SemiBold)
            }
            if ((isOn || timer != null) && onRecover != null) {
                TextButton(onClick = onRecover, modifier = Modifier.fillMaxWidth()
                    .heightIn(min = 48.dp).testTag("puck_recover")) {
                    Text(stringResource(if (timer != null) R.string.home_recover_access else R.string.recovery_lost),
                        color = Fog, fontWeight = FontWeight.SemiBold)
                }
            }
            if (nfc != NfcAvailability.UNAVAILABLE) {
                onPractice?.let { com.andebugulin.nfcguard.ui.nfc.TapCheckLink(it) }
            }
        }
    }
}

@Composable
internal fun PuckStatus(
    mode: Mode?,
    isOn: Boolean,
    nfc: NfcAvailability,
    pairing: Boolean = false,
    enforcing: Boolean = false,
    elapsedMinutes: Long? = null,
    needsReview: Boolean = false,
    otherActive: Boolean = false,
    completedSessions: Int = 0,
    sticker: String? = null,
    checking: Boolean = false,
    timer: TimerSummary? = null,
    welcome: Boolean = false
) {
    val context = LocalContext.current
    val active = (isOn || timer != null) && enforcing
    val accent = when {
        active || welcome -> Lime
        isOn || timer != null || checking || needsReview || nfc != NfcAvailability.READY -> Amber
        else -> Fog
    }
    val title = when {
        welcome -> R.string.first_timer_welcome
        timer != null -> if (enforcing) R.string.tg_focus_on else R.string.tg_focus_requested
        needsReview -> R.string.tg_review_title
        mode == null && nfc == NfcAvailability.UNAVAILABLE -> R.string.tg_nfc_unavailable
        mode == null && nfc == NfcAvailability.OFF -> R.string.tg_nfc_off
        pairing -> R.string.tg_ready_to_scan
        mode == null -> R.string.tg_not_paired
        active -> R.string.tg_focus_on
        isOn -> R.string.tg_focus_requested
        checking -> R.string.trial_stopping
        otherActive -> R.string.tg_puck_off
        else -> R.string.tg_focus_off
    }
    val hint = when {
        welcome -> R.string.first_timer_hint
        checking -> R.string.tap_check
        needsReview -> R.string.tg_review_hint
        nfc == NfcAvailability.UNAVAILABLE && isOn -> R.string.tg_nfc_recovery_hint
        nfc == NfcAvailability.UNAVAILABLE -> R.string.tg_nfc_unavailable_hint
        nfc == NfcAvailability.OFF -> R.string.tg_nfc_off_hint
        pairing -> R.string.tg_pair_scan_hint
        mode == null -> R.string.tg_no_puck_hint
        active -> R.string.tg_tap_to_unblock
        isOn -> R.string.tg_not_monitoring_hint
        else -> R.string.tg_tap_to_focus
    }

    Surface(color = Panel, shape = RoundedCornerShape(28.dp), modifier = Modifier.fillMaxWidth()) {
        Column {
            Column(Modifier.padding(start = 22.dp, end = 22.dp, top = 22.dp, bottom = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(8.dp).background(accent, CircleShape))
                    val label = if (welcome || timer != null) R.string.first_timer_label else R.string.tg_puck_mode
                    Text(mode?.name ?: stringResource(label), color = accent, fontSize = 14.sp,
                        modifier = Modifier.weight(1f), letterSpacing = .6.sp, fontWeight = FontWeight.Bold)
                    if (active && elapsedMinutes != null) {
                        Row(verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            Icon(Icons.Default.Timer, stringResource(R.string.tg_elapsed), Modifier.size(17.dp), tint = Lime)
                            Text(when {
                                elapsedMinutes < 1 -> stringResource(R.string.tg_just_started)
                                elapsedMinutes < 60 -> stringResource(R.string.tg_minutes, elapsedMinutes)
                                else -> stringResource(R.string.tg_hours_minutes, elapsedMinutes / 60, elapsedMinutes % 60)
                            }, color = Lime, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                    Text(stringResource(title), color = if (active) Lime else Cream,
                        fontSize = 36.sp, lineHeight = 40.sp, letterSpacing = (-1).sp,
                        fontWeight = FontWeight.Black, modifier = Modifier.semantics { heading() })
                    Spacer(Modifier.height(8.dp))
                    val instruction = when {
                        timer != null && !enforcing -> stringResource(R.string.first_timer_wait)
                        timer != null && timer.minutesLeft == 0 -> stringResource(R.string.first_timer_due)
                        timer != null -> pluralStringResource(R.plurals.first_timer_left,
                            timer.minutesLeft, timer.name, timer.minutesLeft)
                        sticker.isNullOrBlank() || sticker == stringResource(R.string.tg_tag_name) -> stringResource(hint)
                        hint == R.string.tg_tap_to_unblock -> stringResource(R.string.tap_named_end, sticker)
                        hint == R.string.tg_tap_to_focus -> stringResource(R.string.tap_named_start, sticker)
                        else -> stringResource(hint)
                    }
                    Text(instruction, color = Fog, fontSize = 17.sp, lineHeight = 23.sp)
                }
                if (nfc == NfcAvailability.OFF && (timer == null || timer.hasLinkedSticker)) {
                    Spacer(Modifier.height(14.dp))
                    PuckButton(stringResource(R.string.tg_nfc_settings), { context.openNfcSettings() })
                }
            }
            val daylight = confirmedDaylight(mode?.id, active, checking)
            PuckLandscape(daylight = daylight || (pairing && nfc == NfcAvailability.READY),
                completedSessions = completedSessions)
            if (mode != null) SelectionRow(mode)
        }
    }
}

@Composable
private fun SelectionRow(mode: Mode) {
    var preview by remember(mode.id) { mutableStateOf(false) }
    val count = mode.blockedApps.distinct().size
    val selection = if (mode.blockMode == BlockMode.ALLOW_SELECTED) R.plurals.tg_apps_allowed
        else R.plurals.tg_apps_selected
    Surface(onClick = { preview = true }, color = Panel, contentColor = Cream,
        modifier = Modifier.fillMaxWidth().testTag("tg_selected_apps")) {
        Row(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Default.Apps, null, tint = Lime)
            Text(pluralStringResource(selection, count, count), Modifier.weight(1f), fontWeight = FontWeight.Medium)
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Fog)
        }
    }
    if (preview) BlockedAppsDialog(BlockDecider.ruleFor(listOf(mode)), previewMode = mode.name) { preview = false }
}

@Composable
private fun TodaySummary(log: StatsLog, today: LocalDate, onStats: () -> Unit) {
    val counts = remember(log, today) {
        (6L downTo 0L).map { log.days[today.minusDays(it).toString()]?.attemptCount ?: 0 }
    }
    val peak = counts.maxOrNull()?.coerceAtLeast(1) ?: 1
    val history = stringResource(R.string.tg_week_counts, counts.joinToString())
    Surface(onClick = onStats, shape = RoundedCornerShape(22.dp), color = Panel,
        modifier = Modifier.fillMaxWidth().testTag(TestTags.Home.NAV_STATS)) {
        Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.tg_today), color = Fog, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                Spacer(Modifier.height(4.dp))
                Text(pluralStringResource(R.plurals.tg_attempts, counts.last(), counts.last()),
                    color = Cream, fontSize = 20.sp, lineHeight = 25.sp, fontWeight = FontWeight.Bold)
            }
            if (LocalDensity.current.fontScale <= 1.3f) {
                Row(Modifier.height(42.dp).clearAndSetSemantics { contentDescription = history },
                    verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    counts.forEachIndexed { index, count ->
                        val color = when {
                            count == 0 -> Line
                            index == counts.lastIndex -> Lime
                            else -> Fog
                        }
                        Box(Modifier.width(7.dp).height((4 + 38f * count / peak).dp).background(color, CircleShape))
                    }
                }
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Fog)
        }
    }
}
