package com.andebugulin.nfcguard.ui.home

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.data.ConfigManager
import com.andebugulin.nfcguard.ui.GrassPalette.Amber
import com.andebugulin.nfcguard.ui.GrassPalette.Coral
import com.andebugulin.nfcguard.ui.GrassPalette.Cream
import com.andebugulin.nfcguard.ui.GrassPalette.Fog
import com.andebugulin.nfcguard.ui.GrassPalette.Lime
import com.andebugulin.nfcguard.ui.GrassPalette.Line
import com.andebugulin.nfcguard.ui.GrassPalette.Moss
import com.andebugulin.nfcguard.ui.GrassPalette.Night
import com.andebugulin.nfcguard.ui.GuardianViewModel
import com.andebugulin.nfcguard.ui.TestTags
import com.andebugulin.nfcguard.ui.components.DialogKind
import com.andebugulin.nfcguard.ui.components.GuardianDialog
import com.andebugulin.nfcguard.ui.components.ScreenHeader
import com.andebugulin.nfcguard.ui.actionLabel
import com.andebugulin.nfcguard.ui.safety.SafeRegimeChallengeDialog
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsDialog(
    viewModel: GuardianViewModel,
    appState: AppState,
    fileDispatcher: CoroutineDispatcher = Dispatchers.IO,
    initialPermissions: Boolean = false,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        SettingsDashboard(viewModel, appState, fileDispatcher, initialPermissions, onDismiss)
    }
}

@Composable
internal fun SettingsDashboard(
    viewModel: GuardianViewModel,
    appState: AppState,
    fileDispatcher: CoroutineDispatcher = Dispatchers.IO,
    initialPermissions: Boolean = false,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val fileScope = rememberCoroutineScope()
    var approvedImportState by remember { mutableStateOf<AppState?>(null) }
    var transferStatus by remember { mutableStateOf<Int?>(null) }
    var transferring by remember { mutableStateOf(false) }
    var pendingImportData by remember { mutableStateOf<ConfigManager.ExportData?>(null) }
    var showExportFormatChooser by rememberSaveable { mutableStateOf(false) }
    var showImportChallenge by remember { mutableStateOf(false) }
    val challengeDuration by viewModel.challengeDurationSeconds.collectAsState()
    var showTestChallenge by remember { mutableStateOf(false) }
    var showLimits by rememberSaveable { mutableStateOf(false) }
    var showDurationPicker by rememberSaveable { mutableStateOf(false) }

    fun exportConfig(uri: android.net.Uri, yaml: Boolean) {
        fileScope.launch {
            transferring = true
            val saved = withContext(fileDispatcher) {
                try {
                    val content = if (yaml) ConfigManager.exportToYaml(appState) else ConfigManager.exportToJson(appState)
                    // A document provider may return null, or fail while closing the stream.
                    requireNotNull(context.contentResolver.openOutputStream(uri)).use {
                        it.write(content.toByteArray())
                    }
                    true
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
            }
            transferring = false
            transferStatus = when {
                !saved -> R.string.settings_export_failed
                yaml -> R.string.home_exported_yaml_successfully
                else -> R.string.home_exported_json_successfully
            }
        }
    }

    val exportJsonLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> if (uri != null) exportConfig(uri, yaml = false) }

    val exportYamlLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/x-yaml")
    ) { uri -> if (uri != null) exportConfig(uri, yaml = true) }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) approvedImportState = null
        else fileScope.launch {
            transferring = true
            val data = withContext(fileDispatcher) {
                runCatching {
                    val content = requireNotNull(context.contentResolver.openInputStream(uri))
                        .bufferedReader().use { ConfigManager.readBounded(it) }
                    val fileName = uri.lastPathSegment.orEmpty()
                    val head = content.trimStart()
                    val yaml = fileName.endsWith(".yaml", true) || fileName.endsWith(".yml", true) ||
                        head.startsWith("#") || head.startsWith("version:") || head.startsWith("modes:")
                    ConfigManager.readImport(content, yaml)
                }.getOrNull()
            }
            transferring = false
            if (data == null || approvedImportState == null) {
                transferStatus = R.string.tg_import_invalid
                approvedImportState = null
            } else {
                pendingImportData = data
            }
        }
    }

    fun pickConfig() {
        transferStatus = null
        importLauncher.launch(arrayOf("application/json", "application/x-yaml", "*/*"))
    }

    val safeRegimeEnabled by viewModel.safeRegimeEnabled.collectAsState()
    var showSafeRegimeChallenge by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize().background(Night).windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxSize()) {
            ScreenHeader(stringResource(R.string.home_settings), onDismiss) {
                TextButton(onClick = onDismiss, modifier = Modifier.testTag(TestTags.Settings.DONE)) {
                    Text(actionLabel(R.string.home_done), color = Lime, fontWeight = FontWeight.Bold)
                }
            }
            if (transferring) {
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = Lime, trackColor = Moss)
                Text(stringResource(R.string.tg_settings_working), color = Fog, modifier = Modifier.padding(16.dp))
            }
            transferStatus?.let { message ->
                TransferResult(message, onClose = { transferStatus = null })
            }
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                AccessPanel(initialPermissions)
                ProtectionPanel(
                    enabled = safeRegimeEnabled,
                    duration = challengeDuration,
                    onToggle = { checked ->
                        if (!checked && appState.activeModes.isNotEmpty()) showSafeRegimeChallenge = true
                        else viewModel.setSafeRegimeEnabled(checked)
                    },
                    onEditDuration = { showDurationPicker = true },
                    onPractice = { showTestChallenge = true },
                    onLimits = { showLimits = true }
                )
                BackupPanel(
                    appState = appState,
                    enabled = !transferring,
                    onExport = {
                        transferStatus = null
                        showExportFormatChooser = true
                    },
                    onImport = {
                        approvedImportState = appState
                        if (appState.activeModes.isNotEmpty() || appState.timedModeReactivations.isNotEmpty() ||
                            appState.pausedModeRemainingMs.isNotEmpty()) showImportChallenge = true
                        else pickConfig()
                    }
                )
                MeadowSettings(appState)
            }
        }
    }

    if (showSafeRegimeChallenge) {
        SafeRegimeChallengeDialog(
            actionDescription = stringResource(R.string.home_you_are_trying_to_disable),
            totalDurationSeconds = challengeDuration,
            onComplete = {
                viewModel.setSafeRegimeEnabled(false)
                showSafeRegimeChallenge = false
            },
            onCancel = { showSafeRegimeChallenge = false }
        )
    }

    if (showExportFormatChooser) {
        GuardianDialog(
            title = stringResource(R.string.home_export_format),
            confirmLabel = stringResource(R.string.home_cancel),
            onConfirm = { showExportFormatChooser = false }
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                FormatOption(R.string.home_json, R.string.home_works_with_most_tools, TestTags.Settings.EXPORT_JSON) {
                    showExportFormatChooser = false
                    exportJsonLauncher.launch("guardian_config.json")
                }
                FormatOption(R.string.home_yaml, R.string.home_easy_to_edit_by_hand, TestTags.Settings.EXPORT_YAML) {
                    showExportFormatChooser = false
                    exportYamlLauncher.launch("guardian_config.yaml")
                }
                Text(stringResource(R.string.tg_settings_private), color = Fog, fontSize = 14.sp, lineHeight = 20.sp)
            }
        }
    }

    if (showImportChallenge) {
        SafeRegimeChallengeDialog(
            actionDescription = stringResource(R.string.home_importing_a_config_while_modes),
            totalDurationSeconds = challengeDuration,
            onComplete = {
                showImportChallenge = false
                pickConfig()
            },
            onCancel = { showImportChallenge = false; approvedImportState = null }
        )
    }

    if (showTestChallenge) {
        SafeRegimeChallengeDialog(
            actionDescription = stringResource(R.string.home_this_is_a_practice_run),
            totalDurationSeconds = challengeDuration,
            onComplete = { showTestChallenge = false },
            onCancel = { showTestChallenge = false }
        )
    }

    if (showLimits) {
        GuardianDialog(
            title = stringResource(R.string.limits_title),
            confirmLabel = stringResource(R.string.home_close),
            onConfirm = { showLimits = false }
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                listOf(
                    R.string.limits_force_stop, R.string.limits_uninstall, R.string.limits_safe_mode,
                    R.string.limits_accessibility, R.string.limits_advanced_protection
                ).forEach { Text(stringResource(it), color = Cream, fontSize = 16.sp, lineHeight = 22.sp) }
            }
        }
    }

    if (showDurationPicker) {
        ChallengeDurationDialog(challengeDuration, onDismiss = { showDurationPicker = false }) { seconds ->
            viewModel.setChallengeDurationSeconds(seconds)
            showDurationPicker = false
        }
    }

    pendingImportData?.let { data ->
        val reviewed = approvedImportState ?: return@let
        val stickers = remember(reviewed, data) { StickerImport(reviewed, data) }
        var keepCurrent by remember(stickers) { mutableStateOf(true) }
        fun clearImport() {
            approvedImportState = null
            pendingImportData = null
        }
        fun applyImport(merge: Boolean) {
            if (approvedImportState != reviewed || transferring) return
            clearImport()
            transferring = true
            viewModel.importConfig(stickers.resolve(keepCurrent), mergeMode = merge, reviewed = reviewed) { ok ->
                transferring = false
                transferStatus = when {
                    !ok -> R.string.tg_import_invalid
                    merge -> R.string.home_imported_merged_successfully
                    else -> R.string.home_imported_replaced_successfully
                }
            }
        }
        GuardianDialog(
            title = stringResource(R.string.home_import_config),
            kind = DialogKind.Warning,
            confirmLabel = stringResource(R.string.home_cancel),
            onConfirm = ::clearImport
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(pluralStringResource(R.plurals.settings_mode_count, data.modes.size, data.modes.size), color = Cream)
                Text(pluralStringResource(R.plurals.settings_schedule_count, data.schedules.size, data.schedules.size), color = Cream)
                Text(pluralStringResource(R.plurals.settings_nfc_tag_count, data.nfcTags.size, data.nfcTags.size), color = Cream)
                if (stickers.changes.isNotEmpty()) StickerConflictReview(stickers, keepCurrent) { keepCurrent = it }
                Text(stringResource(R.string.home_replace_will_overwrite_all_current), color = Amber,
                    fontSize = 14.sp, lineHeight = 20.sp)
                Button(
                    onClick = { applyImport(true) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(TestTags.Settings.IMPORT_MERGE),
                    colors = ButtonDefaults.buttonColors(containerColor = Lime, contentColor = Night)
                ) { Text(stringResource(R.string.home_merge)) }
                TextButton(
                    onClick = { applyImport(false) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(TestTags.Settings.IMPORT_REPLACE)
                ) { Text(stringResource(R.string.home_replace), color = Coral) }
            }
        }
    }
}

@Composable
private fun FormatOption(label: Int, description: Int, tag: String, onClick: () -> Unit) {
    Surface(modifier = Modifier.fillMaxWidth().testTag(tag), onClick = onClick,
        shape = RoundedCornerShape(16.dp), color = Moss) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(label), color = Lime, fontWeight = FontWeight.Bold)
            Text(stringResource(description), color = Cream, fontSize = 14.sp, lineHeight = 20.sp)
        }
    }
}

@Composable
private fun ChallengeDurationDialog(currentSeconds: Int, onDismiss: () -> Unit, onConfirm: (Int) -> Unit) {
    var minutes by rememberSaveable { mutableStateOf((currentSeconds / 60).toString()) }
    var seconds by rememberSaveable { mutableStateOf((currentSeconds % 60).toString()) }
    val secs = seconds.toIntOrNull() ?: 0
    val total = (minutes.toIntOrNull() ?: 0) * 60 + secs
    val error = when {
        secs > 59 -> R.string.tg_settings_seconds
        total < GuardianViewModel.CHALLENGE_MIN_SECONDS -> R.string.home_minimum_is_1_00
        else -> null
    }

    GuardianDialog(
        title = stringResource(R.string.home_challenge_duration),
        kind = DialogKind.Edit,
        confirmLabel = stringResource(R.string.home_apply),
        confirmModifier = Modifier.testTag(TestTags.Settings.DURATION_APPLY),
        confirmEnabled = error == null,
        onConfirm = { onConfirm(total) },
        onDismiss = onDismiss,
        dismissLabel = stringResource(R.string.home_cancel)
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.home_how_long_you_must_stay), color = Fog, fontSize = 14.sp, lineHeight = 20.sp)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DurationInput(minutes, R.string.home_min, TestTags.Settings.DURATION_MINUTES) { minutes = it }
                Text(":", color = Cream, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                DurationInput(seconds, R.string.home_sec, TestTags.Settings.DURATION_SECONDS) { seconds = it }
            }
            if (error != null) Text(stringResource(error), color = Coral, fontSize = 14.sp)
        }
    }
}

@Composable
private fun RowScope.DurationInput(value: String, label: Int, tag: String, update: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { update(it.filter(Char::isDigit).take(2)) },
        label = { Text(stringResource(label), fontSize = 14.sp) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.weight(1f).testTag(tag),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = Lime, unfocusedBorderColor = Line,
            focusedTextColor = Cream, unfocusedTextColor = Cream,
            focusedLabelColor = Lime, unfocusedLabelColor = Fog, cursorColor = Lime
        ),
        shape = RoundedCornerShape(16.dp)
    )
}
