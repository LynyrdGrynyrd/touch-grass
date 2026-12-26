package com.andebugulin.nfcguard.ui.puck

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.platform.LocalLifecycleOwner
import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.BlockDecider
import com.andebugulin.nfcguard.service.BlockerService
import com.andebugulin.nfcguard.Mode
import com.andebugulin.nfcguard.PuckEligibility
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.data.Permissions
import com.andebugulin.nfcguard.ui.GrassPalette.Night
import com.andebugulin.nfcguard.ui.GrassPalette.Amber
import com.andebugulin.nfcguard.ui.GrassPalette.Panel
import com.andebugulin.nfcguard.ui.GrassPalette.Moss
import com.andebugulin.nfcguard.ui.GrassPalette.Lime
import com.andebugulin.nfcguard.ui.GrassPalette.Cream
import com.andebugulin.nfcguard.ui.GrassPalette.Fog
import com.andebugulin.nfcguard.ui.GuardianViewModel
import com.andebugulin.nfcguard.ui.TestTags
import com.andebugulin.nfcguard.ui.modes.AppInfo
import com.andebugulin.nfcguard.ui.modes.loadInstalledApps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext


private fun AppState.readyPuckModes() =
    modes.filter { it.tapToToggle && PuckEligibility.issue(this, it) == null }

@Composable
private fun PuckTitle(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Image(painterResource(R.drawable.ic_launcher_foreground), null,
            Modifier.size(38.dp).background(Moss, CircleShape))
        Text(text, color = Cream, fontSize = 22.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun PuckButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(
        onClick = onClick, enabled = enabled, modifier = modifier.fillMaxWidth().heightIn(min = 52.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Lime, contentColor = Night,
            disabledContainerColor = Moss, disabledContentColor = Fog
        ),
        shape = RoundedCornerShape(18.dp)
    ) { Text(text, fontWeight = FontWeight.Bold) }
}

@Composable
private fun enforcementReady(state: AppState): Boolean {
    val context = LocalContext.current
    val status by BlockerService.enforcement.collectAsState()
    var permissions by remember(context) { mutableStateOf(Permissions.allEssentialGranted(context)) }
    LaunchedEffect(context) {
        while (true) {
            permissions = Permissions.allEssentialGranted(context)
            kotlinx.coroutines.delay(1_500)
        }
    }
    return permissions && status == BlockerService.Enforcement(state.activeModes, BlockDecider.ruleFor(state))
}

@Composable
internal fun PuckStatus(
    mode: Mode?,
    isOn: Boolean,
    nfc: NfcAvailability,
    pairing: Boolean = false,
    enforcing: Boolean = false
) {
    val context = LocalContext.current
    Surface(color = Panel, shape = RoundedCornerShape(30.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val active = isOn && enforcing
            val accent = when {
                active -> Lime
                isOn || nfc != NfcAvailability.READY -> Amber
                else -> Fog
            }
            Text(mode?.name ?: stringResource(R.string.tg_puck_mode), color = accent, fontSize = 14.sp,
                letterSpacing = 1.sp, fontWeight = FontWeight.Bold)
            Box(
                Modifier.size(118.dp).background(Moss, CircleShape)
                    .border(if (active) 4.dp else 1.dp, accent, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.size(104.dp))
            }
            Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                Text(
                    stringResource(when {
                        mode == null && nfc == NfcAvailability.UNAVAILABLE -> R.string.tg_nfc_unavailable
                        mode == null && nfc == NfcAvailability.OFF -> R.string.tg_nfc_off
                        pairing -> R.string.tg_ready_to_scan
                        mode == null -> R.string.tg_not_paired
                        isOn && enforcing -> R.string.tg_focus_on
                        isOn -> R.string.tg_focus_requested
                        else -> R.string.tg_focus_off
                    }),
                    color = if (active) Lime else Cream, fontSize = 34.sp, lineHeight = 39.sp, fontWeight = FontWeight.Black
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(when {
                        nfc == NfcAvailability.UNAVAILABLE && isOn -> R.string.tg_nfc_recovery_hint
                        nfc == NfcAvailability.UNAVAILABLE -> R.string.tg_nfc_unavailable_hint
                        nfc == NfcAvailability.OFF -> R.string.tg_nfc_off_hint
                        pairing -> R.string.tg_pair_scan_hint
                        mode == null -> R.string.tg_no_puck_hint
                        isOn && enforcing -> R.string.tg_tap_to_unblock
                        isOn -> R.string.tg_not_monitoring_hint
                        else -> R.string.tg_tap_to_focus
                    }),
                    color = Fog, fontSize = 17.sp, lineHeight = 23.sp
                )
            }
            if (nfc == NfcAvailability.OFF) {
                PuckButton(stringResource(R.string.tg_nfc_settings), { context.openNfcSettings() })
            }
            if (mode != null) {
                val count = mode.blockedApps.size
                Text(
                    if (mode.blockMode == com.andebugulin.nfcguard.BlockMode.ALLOW_SELECTED) {
                        pluralStringResource(R.plurals.tg_apps_allowed, count, count)
                    } else {
                        pluralStringResource(R.plurals.tg_apps_selected, count, count)
                    },
                    color = Lime, fontSize = 13.sp, fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
fun PuckHome(state: AppState, onSetup: () -> Unit, onModes: () -> Unit, onControls: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var ready by remember { mutableStateOf(Permissions.allEssentialGranted(context)) }
    DisposableEffect(lifecycle, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) ready = Permissions.allEssentialGranted(context)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val nfc = rememberNfcAvailability()
    val puckModes = state.readyPuckModes()
    // Show the active puck mode first, then the first configured one.
    val mode = puckModes.firstOrNull { it.id in state.activeModes } ?: puckModes.firstOrNull()
    val otherActive = state.activeModes.any { it != mode?.id }
    val needsReview = mode == null && state.modes.any { it.tapToToggle }
    Column(
        Modifier.fillMaxSize().background(Night).windowInsetsPadding(WindowInsets.systemBars)
            .verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 22.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        PuckTitle(stringResource(R.string.app_name))
        PuckStatus(mode, mode != null && mode.id in state.activeModes, nfc, enforcing = enforcementReady(state))
        if (!ready) {
            Text(stringResource(R.string.tg_permissions_hint), color = Fog, style = MaterialTheme.typography.bodyMedium)
        }
        if (otherActive) {
            Text(stringResource(R.string.tg_other_blocks), color = Fog, style = MaterialTheme.typography.bodyMedium)
        }
        if (needsReview) {
            Text(stringResource(R.string.tg_review_hint), color = Fog, style = MaterialTheme.typography.bodyMedium)
            PuckButton(stringResource(R.string.tg_review_puck), onModes,
                modifier = Modifier.testTag(TestTags.Home.NAV_MODES))
        } else if (mode == null) {
            PuckButton(stringResource(R.string.tg_setup_puck), onSetup, modifier = Modifier.testTag("tg_setup"))
            TextButton(onClick = onModes, modifier = Modifier.testTag(TestTags.Home.NAV_MODES)) {
                Text(stringResource(R.string.tg_manage_modes), color = Lime)
            }
        } else {
            PuckButton(stringResource(R.string.tg_edit_modes), onModes,
                modifier = Modifier.testTag(TestTags.Home.NAV_MODES))
            if (nfc == NfcAvailability.READY) {
                Text(stringResource(R.string.tg_wake_phone), color = Fog, style = MaterialTheme.typography.bodyMedium)
            }
        }
        OutlinedButton(onClick = onControls, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("tg_controls"),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = Lime), shape = RoundedCornerShape(18.dp)) {
            Text(stringResource(R.string.tg_controls))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PuckSetup(
    viewModel: GuardianViewModel,
    state: AppState,
    scannedTag: MutableState<String?>,
    isRegistering: MutableState<Boolean>,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    var step by rememberSaveable { mutableIntStateOf(1) }
    var picked by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var query by rememberSaveable { mutableStateOf("") }
    var pairedModeId by rememberSaveable { mutableStateOf<String?>(null) }
    var pairError by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val installed by produceState<List<AppInfo>?>(null, context) {
        value = withContext(Dispatchers.IO) {
            loadInstalledApps(context).filterNot { it.packageName == context.packageName }
                .sortedBy { it.appName.lowercase() }
        }
    }
    val filtered = remember(installed, query) {
        val term = query.trim()
        installed.orEmpty().filter { it.appName.contains(term, ignoreCase = true) }
    }
    val pairedMode = state.modes.firstOrNull { it.id == pairedModeId }
    val isOn = pairedModeId?.let { it in state.activeModes } == true

    DisposableEffect(step) {
        if (step == 2) scannedTag.value = null
        isRegistering.value = step == 2
        onDispose { isRegistering.value = false }
    }
    LaunchedEffect(step, scannedTag.value) {
        val id = scannedTag.value
        if (step != 2 || saving || id.isNullOrBlank()) return@LaunchedEffect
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
        if (!typing) {
            PuckTitle(stringResource(R.string.app_name))
            Text(stringResource(R.string.tg_step, step), color = Lime, fontSize = 13.sp,
                letterSpacing = 2.sp, fontWeight = FontWeight.Bold)
        }
        if (step == 1) {
            if (!typing) {
                Text(stringResource(R.string.tg_pick_apps), color = Cream, fontSize = 29.sp, fontWeight = FontWeight.Bold)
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
            } else if (!typing) {
                Text(stringResource(R.string.tg_safe_first_pick), color = Fog, style = MaterialTheme.typography.bodyMedium)
            }
            LazyColumn(Modifier.weight(1f)) {
                if (filtered.isEmpty()) {
                    item { Text(stringResource(if (installed == null) R.string.tg_loading_apps else R.string.tg_no_apps),
                        color = Fog, modifier = Modifier.padding(vertical = 16.dp)) }
                }
                items(filtered, key = { it.packageName }) { app ->
                    val selected = app.packageName in picked
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("tg_app_${app.packageName}")
                            .toggleable(value = selected, role = Role.Checkbox, onValueChange = { checked ->
                                picked = if (checked) picked + app.packageName else picked - app.packageName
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
            PuckButton(stringResource(R.string.tg_continue_pair), { step = 2 },
                enabled = picked.isNotEmpty(), modifier = Modifier.testTag("tg_pair_continue"))
        } else {
            val nfc = rememberNfcAvailability()
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (step == 2) {
                    Text(stringResource(R.string.tg_pair), color = Cream, fontSize = 29.sp, fontWeight = FontWeight.Bold)
                    PuckStatus(null, false, nfc, pairing = true)
                    Text(stringResource(R.string.tg_pair_hint), color = Fog, fontSize = 16.sp, lineHeight = 22.sp)
                    if (pairError) Text(stringResource(R.string.tg_pair_error), color = Lime,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    if (saving) CircularProgressIndicator(color = Lime, modifier = Modifier.size(26.dp))
                } else {
                    Text(stringResource(R.string.tg_try_tap), color = Cream, fontSize = 29.sp, fontWeight = FontWeight.Bold)
                    PuckStatus(pairedMode, isOn, nfc, enforcing = enforcementReady(state))
                    if (nfc == NfcAvailability.READY) {
                        Text(stringResource(R.string.tg_try_hint), color = Fog, fontSize = 16.sp, lineHeight = 22.sp)
                    }
                }
            }
            if (step == 3) PuckButton(stringResource(R.string.tg_done), onClose)
        }
        if (step != 3 && !typing) TextButton(onClick = { goBack() }, enabled = !saving) {
            Text(stringResource(if (step == 2) R.string.tg_back else R.string.tg_cancel), color = Fog)
        }
    }
}
