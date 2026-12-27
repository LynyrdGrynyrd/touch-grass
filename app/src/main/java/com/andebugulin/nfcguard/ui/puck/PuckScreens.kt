package com.andebugulin.nfcguard.ui.puck

import com.andebugulin.nfcguard.data.openSelectedApp
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.BlockDecider
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.service.blockReason
import com.andebugulin.nfcguard.ui.visibleClock
import com.andebugulin.nfcguard.ui.rememberPermissionRefresh
import com.andebugulin.nfcguard.ui.GrassPalette.Night
import com.andebugulin.nfcguard.ui.GrassPalette.Moss
import com.andebugulin.nfcguard.ui.GrassPalette.Lime
import com.andebugulin.nfcguard.ui.GrassPalette.Cream
import com.andebugulin.nfcguard.ui.GrassPalette.Fog
import com.andebugulin.nfcguard.ui.GuardianViewModel
import com.andebugulin.nfcguard.ui.modes.AppInfo
import com.andebugulin.nfcguard.ui.modes.loadInstalledApps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext


@Composable
internal fun PuckTitle(text: String, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Image(painterResource(R.drawable.ic_launcher_foreground), null,
            Modifier.size(38.dp).background(Moss, CircleShape))
        Text(text, color = Cream, fontSize = 22.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
internal fun PuckButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(
        onClick = onClick, enabled = enabled, modifier = modifier.fillMaxWidth().heightIn(min = 52.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Lime, contentColor = Night,
            disabledContainerColor = Moss, disabledContentColor = Fog
        ),
        shape = RoundedCornerShape(18.dp)
    ) { Text(text, fontWeight = FontWeight.Bold) }
}

/** Android launchers and critical system apps cannot demonstrate a block. */
internal fun loadTrialApps(context: Context): List<AppInfo> {
    val excluded = trialExclusions(context)
    return loadInstalledApps(context).filterNot { it.packageName in excluded }
        .sortedBy { it.appName.lowercase() }
}

/** Explicit choice from Home. Standalone setup still falls back to the reader capability. */
internal val LocalTimerSetup = staticCompositionLocalOf<Boolean?> { null }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PuckSetup(
    viewModel: GuardianViewModel,
    state: AppState,
    scannedTag: MutableState<String?>,
    isRegistering: MutableState<Boolean>,
    onReviewPermissions: (() -> Unit)? = null,
    onRecover: (() -> Unit)? = null,
    onPractice: (() -> Unit)? = null,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val nfc = rememberNfcAvailability()
    // Keep this route stable when Android settings or a rotation change the reader.
    val requestedTimer = LocalTimerSetup.current
    val timerOnly = rememberSaveable { requestedTimer ?: (nfc == NfcAvailability.UNAVAILABLE) }
    var step by rememberSaveable { mutableIntStateOf(1) }
    var picked by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var query by rememberSaveable { mutableStateOf("") }
    var pairedModeId by rememberSaveable { mutableStateOf<String?>(null) }
    var timerFailed by rememberSaveable { mutableStateOf(false) }
    var pairError by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val installed by produceState<List<AppInfo>?>(null, context) {
        value = withContext(Dispatchers.IO) { loadTrialApps(context) }
    }
    val filtered = remember(installed, query) {
        val term = query.trim()
        installed.orEmpty().filter { it.appName.contains(term, ignoreCase = true) }
    }
    val pairedMode = state.modes.firstOrNull { it.id == pairedModeId }
    val isOn = pairedModeId?.let { it in state.activeModes } == true

    DisposableEffect(step, timerOnly) {
        if (step == 2) scannedTag.value = null
        isRegistering.value = step == 2 && !timerOnly
        onDispose { isRegistering.value = false }
    }
    LaunchedEffect(step, scannedTag.value) {
        val id = scannedTag.value
        if (timerOnly || step != 2 || saving || id.isNullOrBlank()) return@LaunchedEffect
        scannedTag.value = null
        saving = true
        pairError = false
        viewModel.createPuckMode(
            apps = picked.toList(), tagId = id,
            focusName = context.getString(R.string.tg_focus_name),
            tagName = context.getString(R.string.tg_tag_name)
        ) { modeId ->
            saving = false
            if (modeId == null) pairError = true else {
                pairedModeId = modeId
                step = 3
            }
        }
    }
    fun goBack() {
        if (saving) return
        if (step == 2) step = 1 else onClose()
    }
    BackHandler { goBack() }
    val container = Modifier.fillMaxSize().background(Night).windowInsetsPadding(WindowInsets.systemBars)
        .imePadding().padding(horizontal = 24.dp, vertical = 16.dp)
    Column(container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Leave space for the results and the action while typing on small phones.
        val typing = step == 1 && WindowInsets.isImeVisible
        val compact = LocalDensity.current.fontScale > 1.3f || LocalConfiguration.current.screenHeightDp < 560
        if (!typing) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (step == 3) {
                    Text(stringResource(R.string.tg_try_tap), color = Cream, fontSize = 26.sp,
                        lineHeight = 32.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    TextButton(onClick = onClose, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.tg_done), color = Lime)
                    }
                } else {
                    TextButton(onClick = { goBack() }, enabled = !saving) {
                        Text(stringResource(if (step == 2) R.string.tg_back else R.string.tg_cancel), color = Fog)
                    }
                    Spacer(Modifier.weight(1f))
                    Text(stringResource(if (timerOnly) R.string.first_timer_step else R.string.tg_step, step),
                        color = Lime, fontSize = 13.sp, letterSpacing = if (compact) 0.sp else 2.sp,
                        fontWeight = FontWeight.Bold)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                repeat(if (timerOnly) 2 else 3) { index ->
                    Box(Modifier.weight(1f).height(4.dp).background(
                        if (index < step) Lime else Moss, CircleShape))
                }
            }
        }
        if (step == 1) {
            if (!typing && !compact) {
                Text(stringResource(if (timerOnly) R.string.first_timer_picker else R.string.tg_pick_apps),
                    color = Cream, fontSize = 29.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold)
            }
            OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true,
                label = { Text(stringResource(R.string.tg_find_apps)) },
                trailingIcon = {
                    if (query.isNotEmpty()) IconButton(onClick = { query = "" }) {
                        Icon(Icons.Default.Close, contentDescription = stringResource(R.string.tg_clear_search))
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )
            if (picked.isNotEmpty()) {
                Text(
                    pluralStringResource(R.plurals.tg_apps_selected, picked.size, picked.size),
                    color = Lime, style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
            }
            LazyColumn(Modifier.weight(1f).testTag(if (installed != null) "trial:picker" else "trial:loading")) {
                // Keep a scrollable way to reach every result even if the guidance
                // takes several lines on a short display with enlarged text.
                if (!typing && picked.isEmpty()) {
                    item {
                        Text(stringResource(R.string.tg_safe_first_pick), color = Fog,
                            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 12.dp))
                    }
                }
                if (filtered.isEmpty()) {
                    item { Text(stringResource(if (installed == null) R.string.tg_loading_apps else R.string.tg_no_apps),
                        color = Fog, modifier = Modifier.padding(vertical = 16.dp)) }
                }
                items(filtered, key = { it.packageName }) { app ->
                    val selected = app.packageName in picked
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("tg_app_${app.packageName}")
                            .toggleable(value = selected, role = Role.Checkbox, onValueChange = { checked ->
                                picked = when {
                                    !checked -> picked - app.packageName
                                    timerOnly -> listOf(app.packageName)
                                    else -> picked + app.packageName
                                }
                            }).padding(horizontal = 2.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Image(app.icon.asImageBitmap(), null, Modifier.size(32.dp))
                        Text(app.appName, color = Cream, modifier = Modifier.weight(1f), fontSize = 16.sp)
                        Checkbox(selected, onCheckedChange = null, colors = CheckboxDefaults.colors(
                            checkedColor = Lime, checkmarkColor = Night, uncheckedColor = Fog))
                    }
                    HorizontalDivider(color = Moss)
                }
            }
            PuckButton(stringResource(if (timerOnly) R.string.first_timer_continue else R.string.tg_continue_pair),
                { timerFailed = false; step = 2 },
                enabled = picked.isNotEmpty(), modifier = Modifier.testTag("tg_pair_continue"))
        } else {
            val scroll = key(step, isOn) { rememberScrollState() }
            Column(Modifier.weight(1f).verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (timerOnly) {
                    val refresh by rememberPermissionRefresh()
                    val alarmReady = remember(context, refresh) { timerAlarmReady(context) }
                    val seconds by viewModel.challengeDurationSeconds.collectAsStateWithLifecycle()
                    val app = installed?.find { it.packageName == picked.singleOrNull() }
                    if (installed == null) {
                        Text(stringResource(R.string.tg_loading_apps), color = Fog)
                    } else {
                        FirstTimerReview(app?.appName, rememberReadiness(state).permissions, alarmReady,
                            saving, timerFailed, seconds, nfc, onPermissions = { onReviewPermissions?.invoke() }) {
                            if (app != null && !saving) {
                                saving = true
                                viewModel.startFirstTimer(app.packageName) { started ->
                                    saving = false
                                    timerFailed = !started
                                    if (started) onClose()
                                }
                            }
                        }
                    }
                } else if (step == 2) {
                    Text(stringResource(R.string.tg_pair), color = Cream, fontSize = 29.sp, fontWeight = FontWeight.Bold)
                    PuckStatus(null, false, nfc, pairing = true)
                    Text(stringResource(R.string.tg_pair_hint), color = Fog, fontSize = 16.sp, lineHeight = 22.sp)
                    if (pairError) Text(stringResource(R.string.tg_pair_error), color = Lime,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    if (!saving && nfc != NfcAvailability.UNAVAILABLE) {
                        onPractice?.let { com.andebugulin.nfcguard.ui.nfc.TapCheckLink(it) }
                    }
                    if (saving) CircularProgressIndicator(color = Lime, modifier = Modifier.size(26.dp))
                } else {
                    val readiness = rememberReadiness(state)
                    val log by viewModel.statsLog.collectAsStateWithLifecycle()
                    val completedBefore by rememberSaveable(pairedModeId) {
                        mutableIntStateOf(log.completedPuckSessions)
                    }
                    val appId = pairedMode?.blockedApps?.firstOrNull()
                    val app = installed?.find { it.packageName == appId }
                    val rule = remember(state) { BlockDecider.ruleFor(state) }
                    val blocked = app != null && BlockDecider.decide(app.packageName, false,
                        state.activeModes, rule.apps, rule.blockMode) == BlockDecider.Decision.BLOCK
                    // Use the panel’s real rule explanation only after the service has
                    // confirmed the remaining modes. Never promise that one end grants access.
                    val remaining = if (!isOn && blocked && readiness.monitoring) {
                        val now by visibleClock(state.timedModeDeactivations.values + 0L)
                        blockReason(state, app.packageName, now)
                    } else null
                    FirstTapGuide(
                        mode = pairedMode, active = isOn, nfc = nfc,
                        startedAt = state.puckStartedAt[pairedModeId],
                        confirmed = if (state.activeModes.isEmpty()) readiness.idle else readiness.monitoring,
                        permissions = readiness.permissions, completedSessions = log.completedPuckSessions,
                        appName = app?.appName, appBlocked = blocked,
                        remaining = remaining,
                        firstFlower = completedBefore == 0 && log.completedPuckSessions == 1,
                        onOpenApp = { app != null && context.openSelectedApp(app.packageName) },
                        onReviewPermissions = onReviewPermissions, onRecover = onRecover
                    )
                    if (onPractice != null && nfc == NfcAvailability.READY && readiness.permissions &&
                        readiness.idle && pairedMode?.tapToToggle == true && state.activeModes.isEmpty() &&
                        log.completedPuckSessions > completedBefore) {
                        Text(stringResource(R.string.sticker_choose_spot), color = Fog, lineHeight = 22.sp)
                        com.andebugulin.nfcguard.ui.nfc.TapCheckLink(onPractice)
                    }
                }
            }
        }
    }
}
