package com.andebugulin.nfcguard.ui.home

import android.appwidget.AppWidgetManager
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import com.andebugulin.nfcguard.ui.puck.LocalTapOptions
import com.andebugulin.nfcguard.ui.puck.TapOptions
import android.content.ComponentName
import android.view.View
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.andebugulin.nfcguard.data.StatsRepository
import com.andebugulin.nfcguard.service.BlockerService
import com.andebugulin.nfcguard.widget.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.AddToHomeScreen
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.data.Permissions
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
import com.andebugulin.nfcguard.ui.components.InfoDisclosure
import com.andebugulin.nfcguard.ui.actionLabel
import com.andebugulin.nfcguard.ui.onboarding.PermissionsPage
import com.andebugulin.nfcguard.ui.rememberPermissionRefresh

@Composable
internal fun AccessPanel(initialPermissions: Boolean) {
    val context = LocalContext.current
    val refresh by rememberPermissionRefresh()
    val ready = remember(context, refresh) { Permissions.allEssentialGranted(context) }
    val accessibility = remember(context, refresh) { Permissions.hasAccessibility(context) }
    var expanded by rememberSaveable { mutableStateOf(initialPermissions) }
    val accent = if (ready) Lime else Amber
    val prompt = stringResource(if (expanded) R.string.tg_settings_collapse else R.string.tg_settings_expand)

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(color = Moss, shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
            Column {
                Surface(
                    onClick = { expanded = !expanded },
                    color = Moss,
                    modifier = Modifier.fillMaxWidth().testTag("settings:permissions")
                        .semantics { stateDescription = prompt }
                ) {
                    Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.size(40.dp).background(Panel, CircleShape), contentAlignment = Alignment.Center) {
                            Icon(if (ready) Icons.Default.CheckCircle else Icons.Default.Tune,
                                null, Modifier.size(22.dp), tint = accent)
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(stringResource(R.string.home_permissions), color = accent, fontWeight = FontWeight.Bold,
                                fontSize = 13.sp, lineHeight = 17.sp, modifier = Modifier.semantics { heading() })
                            Text(stringResource(if (ready) R.string.tg_settings_ready else R.string.tg_permissions_hint),
                                color = Cream, fontSize = 18.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold)
                        }
                        Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            null, tint = accent)
                    }
                }
                HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = Line)
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(if (accessibility) Icons.Default.Accessibility else Icons.Default.Fullscreen, null,
                            tint = Fog, modifier = Modifier.size(18.dp))
                        Text(stringResource(if (accessibility) R.string.home_force_close_mode else R.string.home_overlay_mode),
                            color = Cream, fontWeight = FontWeight.Bold, fontSize = 13.sp, lineHeight = 17.sp)
                    }
                    Detail(stringResource(if (accessibility) R.string.tg_settings_force_close else R.string.tg_settings_overlay))
                }
            }
        }
        // Keep one owner of the request launchers, OEM guidance and disclosure.
        if (expanded) PermissionsPage()
    }
}

@Composable
internal fun ProtectionPanel(
    enabled: Boolean,
    duration: Int,
    onToggle: (Boolean) -> Unit,
    onEditDuration: () -> Unit,
    onPractice: () -> Unit,
    onLimits: () -> Unit
) {
    val label = actionLabel(R.string.home_anti_bypass_protection)
    SettingsGroup {
        GroupTitle(Icons.Default.Shield, stringResource(R.string.tg_settings_challenge))
        Row(Modifier.padding(start = 18.dp, end = 18.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            InfoDisclosure(stringResource(R.string.home_protected_linking_a_schedule_to), Modifier.weight(1f)) {
                RowTitle(label)
                Spacer(Modifier.height(3.dp))
                Detail(stringResource(if (enabled) R.string.home_risky_actions_need_a_timed else R.string.home_off_nothing_is_protected))
            }
            Switch(
                checked = enabled,
                onCheckedChange = onToggle,
                modifier = Modifier.testTag(TestTags.Settings.SAFE_REGIME_TOGGLE)
                    .semantics { contentDescription = label },
                colors = SwitchDefaults.colors(
                    checkedTrackColor = Lime, checkedThumbColor = Night,
                    uncheckedTrackColor = Moss, uncheckedThumbColor = Fog, uncheckedBorderColor = Fog
                )
            )
        }
        DividerLine()
        SettingsAction(
            Icons.Default.Timer, actionLabel(R.string.home_challenge_duration), TestTags.Settings.CHALLENGE_DURATION_ROW,
            value = "${duration / 60}:${"%02d".format(duration % 60)}", onClick = onEditDuration
        )
        DividerLine()
        SettingsAction(Icons.Default.PlayCircle, actionLabel(R.string.home_test_challenge),
            "settings:practice", onClick = onPractice)
        DividerLine()
        SettingsAction(Icons.Default.Info, stringResource(R.string.limits_title), "settings:limits", onClick = onLimits)
    }
}

@Composable
internal fun BackupPanel(appState: AppState, enabled: Boolean, onExport: () -> Unit, onImport: () -> Unit) {
    SettingsGroup {
        GroupTitle(Icons.Default.Folder, stringResource(R.string.tg_settings_backup))
        Detail(
            stringResource(
                R.string.settings_config_summary,
                pluralStringResource(R.plurals.settings_mode_count, appState.modes.size, appState.modes.size),
                pluralStringResource(R.plurals.settings_schedule_count, appState.schedules.size, appState.schedules.size),
                pluralStringResource(R.plurals.settings_tag_count, appState.nfcTags.size, appState.nfcTags.size)
            ),
            Modifier.padding(start = 18.dp, end = 18.dp, bottom = 14.dp)
        )
        DividerLine()
        SettingsAction(Icons.Default.FileDownload, actionLabel(R.string.home_export_config),
            TestTags.Settings.EXPORT, enabled = enabled, onClick = onExport)
        DividerLine()
        SettingsAction(Icons.Default.FileUpload, actionLabel(R.string.home_import_config),
            TestTags.Settings.IMPORT, enabled = enabled, onClick = onImport)
    }
}

@Composable
internal fun MeadowSettings(state: AppState) {
    val context = LocalContext.current
    val refresh by rememberPermissionRefresh()
    val log by StatsRepository.getInstance(context).log.collectAsStateWithLifecycle()
    val applied by BlockerService.enforcement.collectAsStateWithLifecycle()
    val idle by BlockerService.idle.collectAsStateWithLifecycle()
    val permitted = remember(context, refresh) { Permissions.allEssentialGranted(context) }
    val manager = remember(context) { AppWidgetManager.getInstance(context) }
    val canPin = remember(manager, refresh) {
        runCatching { manager.isRequestPinAppWidgetSupported }.getOrDefault(false)
    }
    val meadow = LocalMeadowPreferences.current ?: com.andebugulin.nfcguard.ui.puck.rememberMeadowPreferences()
    var editing by rememberSaveable { mutableStateOf(false) }
    SettingsGroup {
        SettingsAction(Icons.Default.LocalFlorist, stringResource(R.string.meadow_options), "settings:meadow") {
            editing = true
        }
    }
    if (editing) {
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { editing = false },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
        ) {
            MeadowOptions(meadow, previewSessions = log.completedPuckSessions) { editing = false }
        }
    }
    val options = LocalTapOptions.current ?: remember(context) { TapOptions(context) }
    TapSettings(options)
    MeadowPanel(meadowStatus(state, applied, idle, permitted), log.completedPuckSessions, canPin) {
        // A true result only means the launcher received the request. Android
        // still asks the user to place the widget, so never claim it was added.
        runCatching { manager.requestPinAppWidget(ComponentName(context, MeadowWidget::class.java), null, null) }
            .getOrDefault(false)
    }
}

@Composable
internal fun MeadowPanel(status: MeadowStatus, sessions: Int, canPin: Boolean, requestPin: () -> Boolean) {
    var manual by remember(canPin) { mutableStateOf(!canPin) }
    SettingsGroup {
        GroupTitle(Icons.Default.Widgets, stringResource(R.string.meadow_pin_title))
        key(status, sessions, com.andebugulin.nfcguard.ui.puck.LocalMeadowSeason.current) {
            AndroidView(factory = { context ->
                meadowViews(context, status, sessions).apply(context, android.widget.FrameLayout(context)).apply {
                    setOnClickListener(null)
                    isClickable = false
                    isFocusable = false
                    contentDescription = context.getString(R.string.meadow_pin_preview,
                        findViewById<android.widget.TextView>(R.id.meadow_status).text,
                        findViewById<android.widget.TextView>(R.id.meadow_count).text)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                }
            }, modifier = Modifier.padding(horizontal = 18.dp).height(84.dp).fillMaxWidth())
        }
        Detail(stringResource(R.string.meadow_pin_hint),
            Modifier.padding(horizontal = 18.dp, vertical = 14.dp))
        if (manual) {
            Detail(stringResource(R.string.meadow_pin_manual),
                Modifier.padding(start = 18.dp, end = 18.dp, bottom = 18.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite })
        } else {
            DividerLine()
            SettingsAction(Icons.AutoMirrored.Filled.AddToHomeScreen, stringResource(R.string.meadow_pin_add), "settings:pin") {
                if (!requestPin()) manual = true
            }
        }
    }
}

@Composable
internal fun TapSettings(options: TapOptions) {
    SettingsGroup {
        GroupTitle(Icons.Default.Nfc, stringResource(R.string.session_settings))
        TapChoice("settings:tap_home", stringResource(R.string.session_home),
            stringResource(R.string.session_home_hint), options.returnHome, options::chooseHome)
        DividerLine()
        TapChoice("settings:tap_recap", stringResource(R.string.session_recap),
            stringResource(R.string.session_recap_hint), options.recap, options::chooseRecap)
    }
}

@Composable
private fun TapChoice(tag: String, title: String, hint: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag(tag)
        .toggleable(checked, role = Role.Switch, onValueChange = change)
        .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, color = Cream, fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
            Text(hint, color = Fog, fontSize = 14.sp, lineHeight = 19.sp)
        }
        Switch(checked, onCheckedChange = null, colors = SwitchDefaults.colors(
            checkedTrackColor = Lime, checkedThumbColor = Night, uncheckedTrackColor = Moss))
    }
}

@Composable
private fun SettingsGroup(content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier = Modifier.fillMaxWidth(), color = Panel, shape = RoundedCornerShape(24.dp)) {
        Column(content = content)
    }
}

@Composable
private fun GroupTitle(icon: ImageVector, label: String) {
    Row(Modifier.padding(start = 18.dp, end = 18.dp, top = 18.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(icon, null, Modifier.size(22.dp), tint = Lime)
        Text(label, color = Cream, fontSize = 20.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.semantics { heading() })
    }
}

@Composable
private fun DividerLine() {
    HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = Moss)
}

@Composable
private fun RowTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, color = Cream, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 21.sp)
}

@Composable
private fun Detail(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, color = Fog, fontSize = 14.sp, lineHeight = 19.sp)
}

@Composable
private fun SettingsAction(
    icon: ImageVector,
    label: String,
    tag: String,
    value: String? = null,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Surface(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().testTag(tag), color = Panel) {
        Row(Modifier.heightIn(min = 56.dp).padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(icon, null, Modifier.size(20.dp), tint = Fog)
            RowTitle(label, Modifier.weight(1f))
            if (value != null) {
                Text(value, color = Lime, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(20.dp), tint = Fog)
        }
    }
}

@Composable
internal fun TransferResult(message: Int, onClose: () -> Unit) {
    val success = message != R.string.tg_import_invalid && message != R.string.settings_export_failed
    val accent = if (success) Lime else Coral
    Surface(
        modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 12.dp)
            .testTag(TestTags.Settings.STATUS_MESSAGE).semantics { liveRegion = LiveRegionMode.Polite },
        color = Moss, shape = RoundedCornerShape(20.dp)
    ) {
        Row(Modifier.padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(if (success) Icons.Default.CheckCircle else Icons.Default.ErrorOutline, null,
                tint = accent, modifier = Modifier.size(20.dp))
            Text(stringResource(message), modifier = Modifier.weight(1f), color = Cream,
                fontSize = 15.sp, lineHeight = 20.sp)
            IconButton(onClick = onClose) {
                Icon(Icons.Default.Close, stringResource(R.string.tg_settings_config_close), tint = Fog)
            }
        }
    }
}
