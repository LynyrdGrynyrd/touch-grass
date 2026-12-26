package com.andebugulin.nfcguard.ui.puck

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocalFlorist
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.andebugulin.nfcguard.Mode
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.service.BlockReason
import com.andebugulin.nfcguard.service.details
import com.andebugulin.nfcguard.ui.GrassPalette.Amber
import com.andebugulin.nfcguard.ui.GrassPalette.Cream
import com.andebugulin.nfcguard.ui.GrassPalette.Fog
import com.andebugulin.nfcguard.ui.GrassPalette.Lime
import com.andebugulin.nfcguard.ui.GrassPalette.Panel
import kotlinx.coroutines.delay

private enum class TrialProgress { PAIRED, REQUESTED, CONFIRMED, TRIED }

/** Step three is optional. Only actions from the normal NFC dispatcher change focus. */
@Composable
internal fun FirstTapGuide(
    mode: Mode?,
    active: Boolean,
    startedAt: Long?,
    confirmed: Boolean,
    permissions: Boolean,
    nfc: NfcAvailability,
    completedSessions: Int,
    appName: String?,
    appBlocked: Boolean,
    onOpenApp: () -> Boolean,
    onReviewPermissions: (() -> Unit)?,
    onRecover: (() -> Unit)?,
    remaining: BlockReason? = null,
    firstFlower: Boolean = false
) {
    val context = LocalContext.current
    var progress by rememberSaveable(mode?.id) { mutableStateOf(TrialProgress.PAIRED) }
    var trialStart by rememberSaveable(mode?.id) { mutableStateOf<Long?>(null) }
    var launchFailed by rememberSaveable(active, mode?.id) { mutableStateOf(false) }
    if (mode == null || !mode.tapToToggle) {
        Text(stringResource(R.string.trial_unpaired), color = Fog)
        return
    }
    // A service restart can briefly lose confirmation. Keep the user's place in
    // the same session, but never apply it to a new activation of this puck.
    val sameSession = !active || trialStart == startedAt
    val ready = active && confirmed && permissions
    LaunchedEffect(active, ready, startedAt) {
        if (active) {
            if (trialStart != startedAt || progress == TrialProgress.PAIRED) {
                trialStart = startedAt
                progress = TrialProgress.REQUESTED
            }
            if (ready && progress == TrialProgress.REQUESTED) progress = TrialProgress.CONFIRMED
        }
    }

    val attempted = progress != TrialProgress.PAIRED
    val tried = sameSession && progress == TrialProgress.TRIED
    val ended = !active && confirmed && (progress == TrialProgress.CONFIRMED || tried)
    val waiting = !active && attempted && !confirmed
    // Keep help available after the transient tap banner has disappeared.
    // A late service report, a new tap or a change of mode clears this timeout.
    val checking = permissions && !confirmed && (active || attempted)
    var timeoutReached by rememberSaveable(mode.id, active, startedAt, checking) { mutableStateOf(false) }
    LaunchedEffect(mode.id, active, startedAt, checking) {
        if (checking && !timeoutReached) {
            delay(TAP_CONFIRMATION_TIMEOUT_MS)
            timeoutReached = true
        }
    }
    val timedOut = checking && timeoutReached
    val needsHelp = !permissions || timedOut || (!active && confirmed && progress == TrialProgress.REQUESTED)
    val title = when {
        timedOut -> R.string.trial_status_unknown
        ready -> R.string.tg_focus_on
        active -> R.string.tg_focus_requested
        waiting -> R.string.trial_stopping
        ended -> R.string.trial_ended
        needsHelp -> R.string.trial_permissions
        else -> R.string.trial_paired
    }
    val overlap = remaining?.takeIf { ended && appBlocked && appName != null }
    val hint = when {
        overlap != null -> stringResource(R.string.first_still_paused, appName.orEmpty())
        timedOut -> stringResource(R.string.trial_timeout)
        waiting -> stringResource(R.string.trial_wait)
        ended && appBlocked && appName != null -> stringResource(R.string.trial_other, appName)
        ended -> stringResource(R.string.trial_ended_hint)
        !permissions -> stringResource(R.string.trial_permissions_hint)
        active && !ready -> stringResource(R.string.trial_starting)
        nfc == NfcAvailability.OFF -> stringResource(R.string.tg_nfc_off_hint)
        nfc == NfcAvailability.UNAVAILABLE -> stringResource(R.string.tg_nfc_unavailable_hint)
        tried -> stringResource(R.string.trial_lift)
        ready && appName != null && appBlocked -> stringResource(R.string.trial_check, appName)
        ready -> stringResource(R.string.trial_manual)
        needsHelp -> stringResource(R.string.trial_unconfirmed)
        appName != null -> stringResource(R.string.trial_first_tap, appName)
        else -> stringResource(R.string.tg_try_hint)
    }
    Surface(shape = RoundedCornerShape(28.dp), color = Panel, modifier = Modifier.fillMaxWidth()) {
        Column {
            Column(Modifier.padding(start = 22.dp, end = 22.dp, top = 22.dp, bottom = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(mode.name, color = Fog, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(title), color = if (ready || ended) Lime else Cream, fontSize = 30.sp,
                        lineHeight = 35.sp, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
                    Text(hint, color = Fog, fontSize = 17.sp, lineHeight = 24.sp)
                    if (overlap != null) {
                        Text(overlap.details(context), color = Cream, fontWeight = FontWeight.SemiBold,
                            fontSize = 16.sp, lineHeight = 23.sp, modifier = Modifier.testTag("trial:remaining"))
                        val help = when {
                            overlap.allowList -> R.string.block_not_allowed
                            overlap.causes.size > 1 -> R.string.block_multiple
                            overlap.causes.singleOrNull()?.puck == null && overlap.causes.singleOrNull()?.endsAt == null ->
                                R.string.first_untimed
                            else -> null
                        }
                        if (help != null) Text(stringResource(help), color = Fog, fontSize = 15.sp, lineHeight = 21.sp)
                    } else if (ended && firstFlower && !appBlocked) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.LocalFlorist, null, tint = Lime, modifier = Modifier.size(22.dp))
                            Text(stringResource(R.string.first_flower), color = Lime,
                                fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp)
                        }
                    }
                }
            }
            PuckLandscape(daylight = confirmedDaylight(mode.id, ready, waiting),
                completedSessions = completedSessions)
        }
    }

    val canTry = ready && appBlocked && !tried && nfc == NfcAvailability.READY
    val canRecheck = ended && !appBlocked
    if (appName != null && (canTry || canRecheck)) {
        val action = if (canRecheck && tried) R.string.trial_retry else R.string.trial_open
        PuckButton(stringResource(action, appName), {
            launchFailed = !onOpenApp()
            if (canTry && !launchFailed) progress = TrialProgress.TRIED
        }, Modifier.testTag("tg_trial_open"))
        if (launchFailed) Text(stringResource(R.string.trial_launch_failed), color = Amber,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
    if (needsHelp && onReviewPermissions != null) {
        val label = if (permissions) R.string.trial_check_settings else R.string.tg_permissions_hint
        PuckButton(stringResource(label), onReviewPermissions)
    } else if (ready && tried && onReviewPermissions != null) {
        TextButton(onClick = {
            progress = TrialProgress.CONFIRMED
            onReviewPermissions()
        }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(stringResource(R.string.trial_troubleshoot), color = Lime)
        }
    }
    if (nfc == NfcAvailability.OFF) {
        PuckButton(stringResource(R.string.tg_nfc_settings), { context.openNfcSettings() })
    }
    if (!ended || overlap != null) {
        if (!attempted && !active) Text(stringResource(R.string.trial_before), color = Fog,
            fontSize = 15.sp, lineHeight = 21.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Shield, null, tint = Lime, modifier = Modifier.size(20.dp))
            val help = if (overlap != null) R.string.first_recover_all else R.string.trial_recover
            Text(stringResource(help), color = Cream, fontSize = 15.sp, lineHeight = 21.sp)
        }
        if ((active || overlap != null) && onRecover != null) {
            OutlinedButton(onClick = onRecover, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                shape = RoundedCornerShape(18.dp)) {
                Text(stringResource(R.string.home_recover_access), color = Cream)
            }
        }
    }
}
