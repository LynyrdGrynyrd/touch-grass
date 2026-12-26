package com.andebugulin.nfcguard.ui.puck

import android.os.Build
import android.content.ActivityNotFoundException
import android.content.Intent
import android.view.accessibility.AccessibilityManager
import kotlinx.coroutines.delay
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocalFlorist
import androidx.compose.material.icons.filled.Nfc
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.ui.GrassPalette.Amber
import com.andebugulin.nfcguard.ui.GrassPalette.Cream
import com.andebugulin.nfcguard.ui.GrassPalette.Fog
import com.andebugulin.nfcguard.ui.GrassPalette.Lime
import com.andebugulin.nfcguard.ui.GrassPalette.Moss
import com.andebugulin.nfcguard.ui.GrassPalette.Night

@Composable
internal fun BoxScope.TapFeedbackHost(
    taps: TapFeedback, completedSessions: Int, allowHome: Boolean = false,
    showingFinish: Boolean = false, onReviewPermissions: () -> Unit
) {
    val message by taps.notice.collectAsStateWithLifecycle()
    val item = message ?: return
    val view = LocalView.current
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val foreground = lifecycle.isAtLeast(Lifecycle.State.RESUMED) && LocalWindowInfo.current.isWindowFocused
    // Claim once in a focused window. Losing focus cancels this job and the
    // single-use pulse prevents an old start from sending the user home again.
    LaunchedEffect(item, foreground, allowHome) {
        if (!taps.takePulse(item, foreground)) return@LaunchedEffect
        view.pulse(item.stage)
        if (!allowHome || item.stage != TapStage.STARTED) return@LaunchedEffect
        delay(1_400L)
        if (view.hasWindowFocus() && view.isShown && taps.mayReturnHome(item)) view.goHome()
    }
    if (showingFinish && item.stage == TapStage.ENDED) return
    Box(Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing)
        .widthIn(max = 550.dp).fillMaxWidth().padding(18.dp)) {
        TapBanner(item, completedSessions, onDismiss = taps::dismiss) {
            taps.dismiss()
            onReviewPermissions()
        }
    }
}

// Always go to the launcher, never reveal the app underneath the task.
private fun View.goHome() {
    val accessibility = context.getSystemService(AccessibilityManager::class.java)
    if (accessibility?.isTouchExplorationEnabled == true) return
    val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(home)
    } catch (_: ActivityNotFoundException) {
        // A restricted launcher can decline the request. Leave focus and its status visible.
    } catch (_: SecurityException) {
        // Device policy disallows leaving the app.
    }
}

// Use platform cues, which respect the user's haptic preference and need no vibration permission.
private fun View.pulse(stage: TapStage) {
    if (!isHapticFeedbackEnabled || !hasWindowFocus() || !isShown) return
    val effect = when {
        stage == TapStage.ENDED -> HapticFeedbackConstants.CLOCK_TICK
        Build.VERSION.SDK_INT >= 30 -> HapticFeedbackConstants.CONFIRM
        else -> HapticFeedbackConstants.VIRTUAL_KEY
    }
    performHapticFeedback(effect)
}

@Composable
internal fun TapBanner(
    item: TapNotice, completedSessions: Int, onDismiss: () -> Unit = {}, onReviewPermissions: () -> Unit
) {
    val title = when (item.stage) {
        TapStage.STARTING -> stringResource(R.string.tap_starting, item.name)
        TapStage.ENDING -> stringResource(R.string.tap_ending, item.name)
        TapStage.STARTED -> stringResource(R.string.tap_on, item.name)
        TapStage.ENDED -> stringResource(R.string.tap_off, item.name)
        TapStage.CANCELLED -> stringResource(R.string.tap_cancelled, item.name)
        TapStage.NEEDS_ACCESS -> stringResource(R.string.tap_access)
        TapStage.UNCONFIRMED -> stringResource(R.string.tap_unconfirmed)
        TapStage.UNREADABLE -> stringResource(R.string.tap_no_id)
        TapStage.UNAVAILABLE -> stringResource(R.string.tap_unavailable)
        TapStage.WRONG_TAG -> stringResource(R.string.common_wrong_tag)
        TapStage.UNLINKED -> stringResource(R.string.tap_read)
        TapStage.UNLOCK_ONLY -> item.name
    }
    val detail = when (item.stage) {
        TapStage.STARTED -> pluralStringResource(
            if (item.allowList) R.plurals.home_apps_allowed else R.plurals.home_apps_blocked,
            item.appCount, item.appCount)
        TapStage.ENDED, TapStage.CANCELLED -> when {
            item.remaining.isNotEmpty() -> stringResource(R.string.tap_remaining, item.remaining.joinToString())
            item.stage == TapStage.CANCELLED -> stringResource(R.string.home_no_modes_are_active)
            completedSessions > MeadowMilestone.BLOOM.sessions -> {
                val discovery = MeadowMilestone.latest(completedSessions)
                stringResource(if (discovery?.sessions == completedSessions) discovery.discovery else R.string.tap_completed)
            }
            else -> stringResource(R.string.tap_flower)
        }
        TapStage.NEEDS_ACCESS -> stringResource(R.string.tg_permissions_hint)
        TapStage.UNCONFIRMED -> stringResource(R.string.tap_check)
        TapStage.UNREADABLE -> stringResource(R.string.tap_no_id_help)
        TapStage.UNAVAILABLE -> stringResource(R.string.touch_grass_unavailable)
        TapStage.WRONG_TAG -> if (item.name.isBlank()) stringResource(R.string.common_this_mode_requires_a_specific)
            else stringResource(R.string.tap_wrong, item.name)
        TapStage.UNLINKED -> stringResource(R.string.tap_add)
        TapStage.UNLOCK_ONLY -> stringResource(R.string.tap_unlock_only)
        else -> null
    }
    val icon = when (item.stage) {
        TapStage.STARTED -> Icons.Default.Check
        TapStage.ENDED -> Icons.Default.LocalFlorist
        TapStage.STARTING, TapStage.ENDING, TapStage.CANCELLED -> Icons.Default.Nfc
        else -> Icons.Default.Info
    }
    val accent = when (item.stage) {
        TapStage.UNCONFIRMED, TapStage.NEEDS_ACCESS, TapStage.WRONG_TAG, TapStage.UNAVAILABLE, TapStage.UNREADABLE -> Amber
        TapStage.ENDED -> if (item.remaining.isNotEmpty()) Amber else Lime
        else -> Lime
    }
    val modifier = Modifier.fillMaxWidth().testTag("tap_feedback").semantics(mergeDescendants = true) {
        liveRegion = LiveRegionMode.Polite
    }
    Surface(modifier = modifier, shape = RoundedCornerShape(22.dp), color = Moss,
        border = BorderStroke(1.dp, accent.copy(alpha = .66f)), shadowElevation = 8.dp) {
        Row(Modifier.then(if (item.stage == TapStage.NEEDS_ACCESS)
            Modifier.clickable(onClick = onReviewPermissions) else Modifier).padding(16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            val review = item.stage == TapStage.NEEDS_ACCESS
            if (!review) {
                Surface(shape = CircleShape, color = accent) {
                    Icon(icon, contentDescription = null, tint = Night, modifier = Modifier.padding(10.dp).size(22.dp))
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, color = Cream, fontWeight = FontWeight.Bold, fontSize = 18.sp, lineHeight = 22.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (detail != null) Text(detail, color = Fog, fontSize = 15.sp, lineHeight = 20.sp,
                    maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            if (review) {
                IconButton(onClick = onDismiss, modifier = Modifier.testTag("tap_feedback_dismiss").size(48.dp)) {
                    Icon(Icons.Default.Close, stringResource(R.string.tap_dismiss), tint = Cream)
                }
            }
        }
    }
}
