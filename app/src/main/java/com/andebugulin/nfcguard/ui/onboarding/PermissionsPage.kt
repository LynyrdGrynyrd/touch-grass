package com.andebugulin.nfcguard.ui.onboarding

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Accessibility
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.data.Permissions
import com.andebugulin.nfcguard.ui.GrassPalette
import com.andebugulin.nfcguard.ui.components.AdaptiveRow
import com.andebugulin.nfcguard.ui.components.DialogKind
import com.andebugulin.nfcguard.ui.components.GuardianDialog
import com.andebugulin.nfcguard.ui.components.GuardianType
import com.andebugulin.nfcguard.ui.rememberPermissionRefresh

/** The setup screen and Settings share these checks. Both hosts handle scrolling. */
@Composable
fun PermissionsPage(modifier: Modifier = Modifier, showProgress: Boolean = false) {
    val context = LocalContext.current
    var probe by rememberPermissionRefresh()
    val usage = remember(probe) { Permissions.hasUsageStats(context) }
    val overlay = remember(probe) { Permissions.hasOverlay(context) }
    val battery = remember(probe) { Permissions.hasBatteryExemption(context) }
    val accessibility = remember(probe) { Permissions.hasAccessibility(context) }
    val notifications = remember(probe) { Permissions.hasNotifications(context) }
    val accessibilityRequired = remember { Permissions.accessibilityIsRequired() }
    // Null on stock Android, so the row below simply does not exist there.
    val autostart = remember { Permissions.autostartIntent(context) }
    // Null where the phone gives no way to read the switch (all but Xiaomi).
    val autostartGranted = remember(probe) { Permissions.hasAutostart(context) }

    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { probe++ }

    var batteryAttempted by rememberSaveable { mutableStateOf(false) }

    // Play's AccessibilityService policy requires a disclosure the user must
    // affirmatively accept or decline before the permission is requested —
    // tapping away must not count as consent. GRANT opens this dialog instead
    // of the system screen directly; only ALLOW launches it.
    var showAccessibilityConsent by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (showProgress) {
            val checks = listOfNotNull(
                usage, overlay, battery, accessibility.takeIf { accessibilityRequired }, autostartGranted
            )
            PermissionProgress(checks.count { it }, checks.size)
        }
        PermissionRow(
            icon = Icons.Default.Visibility,
            name = stringResource(R.string.onb_usage_access),
            why = stringResource(R.string.onb_see_which_app_is_open),
            detail = stringResource(R.string.onb_nfcguard_needs_to_know_which),
            granted = usage,
            onGrant = { context.launch(Permissions.usageAccessIntent()) }
        )
        PermissionRow(
            icon = Icons.Default.Fullscreen,
            name = stringResource(R.string.onb_display_over_apps),
            why = stringResource(R.string.onb_show_the_block_screen),
            detail = stringResource(R.string.onb_draws_the_blocker_on_top),
            granted = overlay,
            onGrant = { context.launch(Permissions.overlayIntent(context)) }
        )
        // Battery is the row that most often disagrees with the user. Several
        // OEMs (MIUI especially) keep their own power-saving switch alongside
        // Android's, and only Android's is visible to
        // `isIgnoringBatteryOptimizations` — so granting the OEM one leaves
        // this saying GRANT and looks broken. The action escalates instead of
        // repeating itself: the per-app dialog first, then the full list.
        PermissionRow(
            icon = Icons.Default.BatteryFull,
            name = stringResource(R.string.onb_battery),
            why = stringResource(R.string.onb_keep_running_in_the_background),
            detail = stringResource(R.string.onb_stops_android_shutting_nfcguard_down),
            granted = battery,
            grantLabel = if (batteryAttempted) stringResource(R.string.home_settings) else stringResource(R.string.onb_grant),
            onGrant = {
                val intent = if (batteryAttempted) {
                    Permissions.batteryFallbackIntent()
                } else {
                    Permissions.batteryIntent(context)
                }
                if (!context.launch(intent)) context.launch(Permissions.batteryFallbackIntent())
                batteryAttempted = true
            }
        )
        // Only some manufacturers require the accessibility service. Unknown
        // autostart status is a manual check, never counted as a grant.
        if (accessibilityRequired) {
            AccessibilityRow(true, accessibility) { showAccessibilityConsent = true }
        }
        if (autostartGranted != null) {
            AutostartRow(autostartGranted) {
                context.launch(autostart ?: Permissions.appDetailsIntent(context))
            }
        }
        if (Build.VERSION.SDK_INT >= 33 && (!usage || !overlay || (accessibilityRequired && !accessibility))) {
            RestrictedSettingsHelp(onOpenAppInfo = {
                context.launch(Permissions.appDetailsIntent(context))
            })
        }

        if (!accessibilityRequired || Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            SectionDivider(stringResource(R.string.modes_optional), Modifier.padding(top = 12.dp))
        }
        if (!accessibilityRequired) {
            AccessibilityRow(false, accessibility) { showAccessibilityConsent = true }
        }
        // Before Android 13 there is no runtime notification permission to grant.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            PermissionRow(
                icon = Icons.Default.Notifications,
                name = stringResource(R.string.onb_notifications),
                why = stringResource(R.string.onb_show_which_modes_are_on),
                detail = stringResource(R.string.onb_blocking_works_fine_without_this),
                granted = notifications,
                onGrant = { notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
            )
        }

        // Not a permission Android will tell us about, so it can never show
        // GRANTED. A heading that says so is the honest alternative to a row
        // that looks permanently un-granted.
        SectionDivider(stringResource(R.string.onb_system_settings), Modifier.padding(top = 12.dp))
        BackgroundHelp()
        if (autostart != null && autostartGranted == null) {
            AutostartRow(null) { context.launch(autostart) }
        }

        PermissionRow(
            icon = Icons.AutoMirrored.Filled.OpenInNew,
            name = stringResource(R.string.onb_pause_if_unused),
            why = stringResource(R.string.onb_turn_it_off_in_app),
            detail = stringResource(R.string.onb_android_hibernates_apps_it_thinks),
            // Not a permission — nothing to query, so it never reports granted.
            granted = false,
            grantLabel = stringResource(R.string.onb_open),
            onGrant = { context.launch(Permissions.appDetailsIntent(context)) }
        )
    }

    if (showAccessibilityConsent) {
        GuardianDialog(
            title = stringResource(R.string.onb_accessibility_access),
            kind = DialogKind.Warning,
            confirmLabel = stringResource(R.string.onb_allow),
            onConfirm = {
                showAccessibilityConsent = false
                context.launch(Permissions.accessibilityIntent())
            },
            dismissLabel = stringResource(R.string.onb_dont_allow),
            // Tapping away or pressing back must decline, never grant —
            // onDismiss is explicit here so GuardianDialog's onDismissRequest
            // never falls back to onConfirm.
            onDismiss = { showAccessibilityConsent = false }
        ) {
            Text(
                stringResource(R.string.onb_nfcguard_uses_androids_accessibility_api),
                color = GrassPalette.Cream, fontSize = 15.sp, lineHeight = 21.sp,
                modifier = Modifier.verticalScroll(rememberScrollState())
            )
        }
    }
}

@Composable
private fun BackgroundHelp() {
    val context = LocalContext.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    val status = stringResource(if (expanded) R.string.tg_details_shown else R.string.tg_details_hidden)
    TextButton(
        onClick = { expanded = !expanded },
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { stateDescription = status },
        colors = ButtonDefaults.textButtonColors(contentColor = GrassPalette.Lime)
    ) { Text(stringResource(R.string.bg_help_title)) }
    if (!expanded) return

    val advice = backgroundAdvice(Build.MANUFACTURER)
    Text(stringResource(advice), color = GrassPalette.Cream, style = GuardianType.Body)
    Text(stringResource(R.string.bg_help_recheck), color = GrassPalette.Fog, style = GuardianType.Body)
    TextButton(
        onClick = { context.openBackgroundSettings(Build.MANUFACTURER) },
        modifier = Modifier.heightIn(min = 48.dp),
        colors = ButtonDefaults.textButtonColors(contentColor = GrassPalette.Lime)
    ) {
        Text(stringResource(if (advice == R.string.bg_help_samsung)
            R.string.bg_help_sleep else R.string.bg_help_info))
    }
}

internal fun backgroundAdvice(manufacturer: String): Int = when (manufacturer.trim().lowercase()) {
    "samsung" -> R.string.bg_help_samsung
    "xiaomi", "redmi", "poco" -> R.string.bg_help_xiaomi
    "oneplus", "oppo", "realme" -> R.string.bg_help_oneplus
    "huawei", "honor" -> R.string.bg_help_huawei
    "vivo", "iqoo" -> R.string.bg_help_vivo
    else -> R.string.bg_help_android
}

internal fun Context.openBackgroundSettings(manufacturer: String) {
    // https://developer.samsung.com/mobile/app-management.html
    if (backgroundAdvice(manufacturer) == R.string.bg_help_samsung) {
        val list = Intent("com.samsung.android.sm.ACTION_OPEN_CHECKABLE_LISTACTIVITY")
            .setPackage("com.samsung.android.lool").putExtra("activity_type", 2)
        if (launch(list)) return
    }
    launch(Permissions.appDetailsIntent(this))
}

@Composable
private fun RestrictedSettingsHelp(onOpenAppInfo: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = GrassPalette.Moss
    ) {
        Column(
            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(stringResource(R.string.tg_restricted_title),
                color = GrassPalette.Cream, style = GuardianType.Label)
            Text(stringResource(R.string.tg_restricted_body),
                color = GrassPalette.Fog, style = GuardianType.Body)
            TextButton(
                onClick = onOpenAppInfo,
                colors = ButtonDefaults.textButtonColors(contentColor = GrassPalette.Lime)
            ) { Text(stringResource(R.string.tg_restricted_open)) }
        }
    }
}

/** Starts [intent], reporting whether any activity was there to handle it. */
private fun Context.launch(intent: Intent): Boolean =
    runCatching { startActivity(intent) }.isSuccess

@Composable
private fun PermissionProgress(ready: Int, total: Int) {
    Column(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 6.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)) {
        AdaptiveRow(
            minMainWidth = 138.dp,
            main = { SectionDivider(stringResource(R.string.home_permissions)) },
            trailing = {
                Text(pluralStringResource(R.plurals.tg_welcome_progress, total, ready, total),
                    color = GrassPalette.Lime, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
        )
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            repeat(total) { index ->
                Box(Modifier.weight(1f).height(5.dp).background(
                    if (index < ready) GrassPalette.Lime else GrassPalette.Line,
                    RoundedCornerShape(4.dp)
                ))
            }
        }
        if (ready < total) {
            Text(stringResource(R.string.tg_welcome_access), color = GrassPalette.Fog,
                fontSize = 15.sp, lineHeight = 20.sp)
        }
    }
}

@Composable
private fun AccessibilityRow(required: Boolean, granted: Boolean, onGrant: () -> Unit) {
    PermissionRow(
        icon = Icons.Default.Accessibility,
        name = stringResource(R.string.onb_accessibility),
        why = stringResource(if (required) R.string.onb_required_on_this_device
            else R.string.onb_faster_more_reliable_blocking),
        detail = stringResource(if (required) R.string.onb_your_device_has_a_detection
            else R.string.onb_lets_nfcguard_close_a_blocked),
        granted = granted,
        onGrant = onGrant
    )
}

@Composable
private fun AutostartRow(granted: Boolean?, onGrant: () -> Unit) {
    PermissionRow(
        icon = Icons.Default.RestartAlt,
        name = stringResource(R.string.onb_autostart),
        why = stringResource(R.string.onb_keep_schedules_on_time),
        detail = stringResource(R.string.onb_your_phone_keeps_a_list) +
            if (granted == null) "\n\n" + stringResource(R.string.onb_your_phone_gives_no_way) else "",
        granted = granted == true,
        grantLabel = stringResource(R.string.onb_open),
        onGrant = onGrant
    )
}

@Composable
private fun PermissionRow(
    icon: ImageVector,
    name: String,
    why: String,
    detail: String,
    granted: Boolean,
    onGrant: () -> Unit,
    grantLabel: String = stringResource(R.string.onb_grant)
) {
    var expanded by rememberSaveable(name) { mutableStateOf(false) }
    val explanation = if (expanded) stringResource(R.string.tg_permission_hide)
        else stringResource(R.string.tg_permission_details, name)
    val details = stringResource(if (expanded) R.string.tg_details_shown else R.string.tg_details_hidden)
    val largeText = LocalDensity.current.fontScale > 1.2f
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("permission:$name"),
        shape = RoundedCornerShape(18.dp), color = GrassPalette.Panel
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            AdaptiveRow(
                minMainWidth = if (largeText) 300.dp else 184.dp, spacing = 8.dp,
                main = {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .clickable(role = Role.Button, onClickLabel = explanation) { expanded = !expanded }
                        .semantics { stateDescription = details },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                        Icon(icon, null, Modifier.size(20.dp), tint = GrassPalette.Lime)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(name, fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Bold,
                                color = GrassPalette.Cream)
                            Text(why, fontSize = 13.sp, lineHeight = 17.sp, color = GrassPalette.Fog)
                        }
                        Icon(Icons.Outlined.Info, null, Modifier.size(17.dp),
                            tint = if (expanded) GrassPalette.Lime else GrassPalette.Fog)
                    }
                },
                trailing = {
                    if (granted) {
                        val status = stringResource(R.string.onb_granted)
                        Row(Modifier.heightIn(min = 40.dp).semantics { contentDescription = "$name, $status" },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            Icon(Icons.Default.CheckCircle, null, tint = GrassPalette.Lime, modifier = Modifier.size(17.dp))
                            Text(stringResource(R.string.onb_granted_2), color = GrassPalette.Lime,
                                fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    } else {
                        Button(onClick = onGrant,
                            modifier = Modifier.widthIn(min = 82.dp).heightIn(min = 48.dp)
                                .semantics { contentDescription = "$grantLabel $name" },
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = GrassPalette.Moss,
                                contentColor = GrassPalette.Lime)
                        ) {
                            Text(grantLabel, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            )
            // The explanation gets the full card width even when the action is alongside the name.
            if (expanded) {
                Text(detail, color = GrassPalette.Fog, fontSize = 15.sp, lineHeight = 21.sp,
                    modifier = Modifier.padding(top = 12.dp))
            }
        }
    }
}

@Composable
private fun SectionDivider(label: String, modifier: Modifier = Modifier) {
    Text(label, fontSize = 14.sp, letterSpacing = 1.sp, fontWeight = FontWeight.Bold,
        color = GrassPalette.Cream, modifier = modifier.semantics { heading() })
}
