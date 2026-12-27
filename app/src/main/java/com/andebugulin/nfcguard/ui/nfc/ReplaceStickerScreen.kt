package com.andebugulin.nfcguard.ui.nfc

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.StickerReplacement
import com.andebugulin.nfcguard.ui.GrassPalette.Amber
import com.andebugulin.nfcguard.ui.GrassPalette.Cream
import com.andebugulin.nfcguard.ui.GrassPalette.Fog
import com.andebugulin.nfcguard.ui.GrassPalette.Lime
import com.andebugulin.nfcguard.ui.GrassPalette.Line
import com.andebugulin.nfcguard.ui.GrassPalette.Moss
import com.andebugulin.nfcguard.ui.GrassPalette.Night
import com.andebugulin.nfcguard.ui.GrassPalette.Panel
import com.andebugulin.nfcguard.ui.components.ScreenHeader
import com.andebugulin.nfcguard.ui.nfc.StickerSwap.Hint
import com.andebugulin.nfcguard.ui.nfc.StickerSwap.Step
import com.andebugulin.nfcguard.ui.puck.NfcAvailability
import com.andebugulin.nfcguard.ui.puck.PuckButton
import com.andebugulin.nfcguard.ui.puck.openNfcSettings
import com.andebugulin.nfcguard.ui.safety.SafeRegimeChallengeDialog

@Composable
internal fun ReplaceStickerScreen(
    swap: StickerSwap?,
    nfc: NfcAvailability,
    duration: Int,
    onBack: () -> Unit,
    onSave: (StickerSwap) -> Unit,
    onRefresh: (String) -> Unit
) {
    val context = LocalContext.current
    val scroll = rememberScrollState()
    var challenge by remember(swap) { mutableStateOf(false) }
    val step = swap?.step
    val testing = step == Step.TESTING
    val done = step == Step.DONE || testing || step == Step.TESTED
    val stale = step == null || step == Step.STALE
    val scanning = step == Step.SCAN || step == Step.LIFT || testing
    val offline = scanning && nfc != NfcAvailability.READY
    val hint = swap?.hint
    val ready = if (swap != null && swap.awaitingLift && !offline) {
        val view = LocalView.current
        val deadline = swap.readyAt
        rememberLiftReady(deadline) {
            if (swap.step == step && swap.readyAt == deadline &&
                view.isHapticFeedbackEnabled && view.hasWindowFocus() && view.isShown) {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            }
        }
    } else false
    val name = swap?.plan?.sticker?.name.orEmpty()
    val wait = if (duration % 60 == 0) stringResource(R.string.tg_minutes, duration / 60)
        else stringResource(R.string.replace_seconds, duration)
    LaunchedEffect(swap, step, hint, offline) { scroll.scrollTo(0) }

    Box(Modifier.fillMaxSize().background(Night).windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 520.dp).fillMaxSize()) {
            ScreenHeader(stringResource(R.string.replace_title), onBack)
            Column(Modifier.fillMaxWidth().verticalScroll(scroll).padding(horizontal = 20.dp)
                .padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                val title = when {
                    stale -> R.string.replace_restart
                    step == Step.DONE -> R.string.replace_done
                    step == Step.TESTED -> R.string.replace_test_passed
                    offline -> if (nfc == NfcAvailability.OFF) R.string.tg_nfc_off else R.string.tg_nfc_unavailable
                    testing && hint == Hint.DIFFERENT -> R.string.replace_test_other
                    testing && (hint == null || hint == Hint.TOO_SOON) -> R.string.replace_test_tap
                    step == Step.PROTECTED -> R.string.replace_protected
                    step == Step.VERIFIED -> R.string.replace_verified
                    step == Step.SAVING -> R.string.replace_saving
                    hint == Hint.DIFFERENT -> R.string.replace_other
                    hint == Hint.ORIGINAL -> R.string.replace_original
                    hint == Hint.UNREADABLE -> R.string.replace_unreadable
                    hint == Hint.IN_USE -> R.string.replace_in_use
                    step == Step.LIFT -> R.string.replace_second
                    else -> R.string.replace_first
                }
                val detail = when {
                    swap == null -> R.string.replace_expired
                    stale -> R.string.replace_stale
                    step == Step.DONE -> R.string.replace_done_note
                    step == Step.TESTED -> R.string.replace_test_passed_note
                    ready -> if (testing) R.string.replace_test_note else R.string.replace_second_note
                    testing && offline -> R.string.replace_test_offline
                    testing && hint == Hint.TOO_SOON -> R.string.replace_early
                    testing -> R.string.replace_test_note
                    offline -> if (nfc == NfcAvailability.OFF) R.string.replace_unavailable else R.string.nfc_no_reader
                    step == Step.PROTECTED -> R.string.replace_protected_note
                    step == Step.VERIFIED -> R.string.replace_verified_note
                    step == Step.SAVING -> null
                    hint == Hint.TOO_SOON -> R.string.replace_early
                    hint != null -> R.string.replace_different_note
                    step == Step.LIFT -> R.string.replace_second_note
                    else -> R.string.replace_first_note
                }
                Surface(color = Moss, shape = RoundedCornerShape(26.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (!stale) TransferArt(done, !testing && (done || step == Step.VERIFIED || step == Step.SAVING))
                        Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(if (step == Step.DONE || step == Step.TESTED) stringResource(title, name) else stringResource(title),
                                color = if (!ready && (hint != null || stale || offline)) Amber else Cream,
                                fontSize = 25.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold,
                                modifier = Modifier.semantics { heading() })
                            if (detail != null) Text(if (step == Step.PROTECTED) stringResource(detail, wait)
                                else stringResource(detail), color = Fog, fontSize = 16.sp, lineHeight = 22.sp)
                            // A quiet reader alone cannot tell us the sticker was lifted.
                            if (ready) Text(stringResource(R.string.sticker_tap_now), color = Lime,
                                fontSize = 16.sp, fontWeight = FontWeight.Bold, lineHeight = 22.sp)
                        }
                    }
                }
                if (swap != null && step == Step.DONE) {
                    OutlinedButton(
                        onClick = { swap.beginTest(android.os.SystemClock.elapsedRealtime()) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("replace:test"),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Lime)
                    ) { Text(stringResource(R.string.replace_test)) }
                }
                if (!stale && step != Step.TESTED && !testing) TransferSummary(swap.plan, done)
                if (testing && nfc == NfcAvailability.OFF)
                    PuckButton(stringResource(R.string.tg_nfc_settings), { context.openNfcSettings() })
                when {
                    done || swap == null -> PuckButton(stringResource(R.string.replace_back), onBack,
                        Modifier.testTag("replace:done"))
                    stale -> PuckButton(stringResource(R.string.replace_refresh),
                        { onRefresh(swap.plan.sticker.id) }, Modifier.testTag("replace:refresh"))
                    step == Step.PROTECTED -> PuckButton(stringResource(R.string.replace_check),
                        { challenge = true }, Modifier.testTag("replace:challenge"))
                    step == Step.VERIFIED -> PuckButton(stringResource(R.string.replace_apply),
                        { onSave(swap) }, Modifier.testTag("replace:apply"))
                    offline && nfc == NfcAvailability.OFF ->
                        PuckButton(stringResource(R.string.tg_nfc_settings), { context.openNfcSettings() })
                }
                if (swap != null && (!done || testing) && !stale && step != Step.SAVING) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(Icons.Default.Shield, null, tint = Lime, modifier = Modifier.size(19.dp))
                        Text(stringResource(R.string.replace_safe), color = Fog, fontSize = 14.sp, lineHeight = 20.sp)
                    }
                }
                if (step == Step.VERIFIED || step == Step.LIFT) TextButton(
                    onClick = { swap?.retry() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .testTag("replace:retry")) { Text(stringResource(R.string.replace_retry), color = Lime) }
                if (!done && swap != null && step != Step.SAVING) TextButton(
                    onClick = onBack, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .testTag("replace:cancel")) { Text(stringResource(R.string.replace_cancel), color = Cream) }
            }
        }
    }
    if (challenge && swap != null) SafeRegimeChallengeDialog(
        actionDescription = stringResource(R.string.replace_named, name), totalDurationSeconds = duration,
        onComplete = { challenge = false; swap.approve() }, onCancel = { challenge = false }
    )
}

@Composable
private fun TransferArt(done: Boolean, matched: Boolean) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(18.dp,
        Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
        if (!done) {
            StickerDisc(Fog, false)
            Icon(Icons.AutoMirrored.Filled.ArrowForward, null, tint = Lime, modifier = Modifier.size(23.dp))
        }
        StickerDisc(Lime, matched)
    }
}

@Composable
private fun StickerDisc(color: Color, confirmed: Boolean) {
    Box(Modifier.size(68.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            val radius = size.minDimension / 2
            drawCircle(color.copy(alpha = .11f), radius)
            drawCircle(Night, radius * .82f, center + Offset(0f, 3.dp.toPx()))
            drawCircle(color, radius * .82f)
            drawCircle(Night.copy(alpha = .32f), radius * .69f, style = Stroke(1.dp.toPx()))
            drawCircle(Color.White.copy(alpha = .32f), radius * .62f, style = Stroke(1.dp.toPx()))
        }
        Icon(if (confirmed) Icons.Default.Check else Icons.Default.Nfc, null, tint = Night, modifier = Modifier.size(27.dp))
    }
}

@Composable
private fun TransferSummary(plan: StickerReplacement, done: Boolean) {
    Surface(Modifier.fillMaxWidth(), color = Panel, shape = RoundedCornerShape(22.dp)) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(if (done) R.string.replace_moved else R.string.replace_review),
                fontWeight = FontWeight.Bold, color = Lime, fontSize = 15.sp, modifier = Modifier.semantics { heading() })
            Text(plan.sticker.name, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Cream)
            val linked = plan.linked.filter { plan.sticker.id in it.effectiveNfcTagIds ||
                "ANY" in it.effectiveNfcTagIds }
            if (linked.isEmpty()) {
                Text(stringResource(if (done) R.string.replace_spare_done else R.string.replace_spare), color = Fog)
            }
            for (mode in linked) {
                HorizontalDivider(color = Line)
                Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(if (mode.tapToToggle) R.string.tg_tag_toggle_mode else R.string.tg_tag_unlock_mode,
                        mode.name), color = Cream, lineHeight = 21.sp)
                    mode.getLimitForTag(plan.sticker.id)?.let {
                        Text(stringResource(R.string.nfc_break_limit, stringResource(R.string.tg_minutes, it)), color = Amber)
                    }
                }
            }
            if (plan.reviewed.modes.any { it.effectiveNfcTagIds.isEmpty() || "ANY" in it.effectiveNfcTagIds })
                Text(stringResource(R.string.replace_wildcard), color = Fog, fontSize = 14.sp, lineHeight = 20.sp)
        }
    }
}
