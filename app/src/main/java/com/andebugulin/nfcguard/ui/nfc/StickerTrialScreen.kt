package com.andebugulin.nfcguard.ui.nfc

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.ui.GrassPalette.Amber
import com.andebugulin.nfcguard.ui.GrassPalette.Coral
import com.andebugulin.nfcguard.ui.GrassPalette.Cream
import com.andebugulin.nfcguard.ui.GrassPalette.Fog
import com.andebugulin.nfcguard.ui.GrassPalette.Lime
import com.andebugulin.nfcguard.ui.GrassPalette.Moss
import com.andebugulin.nfcguard.ui.GrassPalette.Night
import com.andebugulin.nfcguard.ui.GrassPalette.Panel
import com.andebugulin.nfcguard.ui.components.ScreenHeader
import com.andebugulin.nfcguard.ui.puck.NfcAvailability
import com.andebugulin.nfcguard.ui.puck.PuckButton
import com.andebugulin.nfcguard.ui.puck.openNfcSettings

@Composable
internal fun StickerTrialLink(onClick: () -> Unit) {
    Surface(onClick = onClick, modifier = Modifier.fillMaxWidth().testTag("trial:open"),
        shape = RoundedCornerShape(20.dp), color = Moss) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Default.Nfc, null, tint = Lime)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.trial_sticker_link), color = Cream,
                    fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold)
                Detail(R.string.trial_sticker_link_hint)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Fog)
        }
    }
}

@Composable
internal fun StickerTrialScreen(trial: StickerTrial, nfc: NfcAvailability, onBack: () -> Unit) {
    val context = LocalContext.current
    val scroll = rememberScrollState()
    val view = LocalView.current
    val count = trial.attempts.size
    var previousCount by remember(trial) { mutableIntStateOf(count) }
    LaunchedEffect(count, trial.armed, trial.placement) {
        if (count > previousCount && trial.attempts.lastOrNull() == StickerAttempt.MATCH &&
            view.hasWindowFocus() && view.isShown) {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        previousCount = count
        scroll.scrollTo(0)
    }
    LaunchedEffect(nfc) {
        if (nfc != NfcAvailability.READY) trial.cancelAttempt()
    }
    Box(Modifier.fillMaxSize().background(Night).windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 520.dp).fillMaxSize()) {
            ScreenHeader(stringResource(R.string.trial_sticker_title), onBack)
            Column(Modifier.fillMaxWidth().verticalScroll(scroll)
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (trial.complete) {
                    TrialResults(trial, onBack)
                } else if (nfc != NfcAvailability.READY) {
                    val off = nfc == NfcAvailability.OFF
                    Title(stringResource(if (off) R.string.tg_nfc_off else R.string.tg_nfc_unavailable))
                    Detail(if (off) R.string.trial_sticker_off else R.string.tg_nfc_unavailable_hint)
                    if (off) PuckButton(stringResource(R.string.tg_nfc_settings), { context.openNfcSettings() })
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(Icons.Default.Shield, null, tint = Lime, modifier = Modifier.size(22.dp))
                        Detail(R.string.practice_safe)
                    }
                    TrialGuide(trial)
                    if (trial.armed) {
                        OutlinedButton(onClick = { trial.missed() },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("trial:miss"),
                            shape = RoundedCornerShape(18.dp)) {
                            Text(stringResource(R.string.trial_sticker_miss), color = Cream,
                                fontWeight = FontWeight.Bold)
                        }
                        TextButton(onClick = trial::cancelAttempt,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("trial:cancel")) {
                            Text(stringResource(R.string.trial_sticker_cancel), color = Cream)
                        }
                    } else {
                        ArmButton(trial)
                    }
                    if (trial.previous.isNotEmpty()) {
                        RoundOverview(trial.otherPlacement, trial.previous)
                    }
                }
                Detail(R.string.trial_sticker_privacy)
            }
        }
    }
}

@Composable
private fun ArmButton(trial: StickerTrial) {
    val ready = rememberLiftReady(trial.readyAt)
    PuckButton(if (ready) stringResource(R.string.trial_sticker_prepare, trial.attempts.size + 1)
        else stringResource(R.string.trial_sticker_lift), { trial.arm() },
        modifier = Modifier.testTag("trial:arm"), enabled = ready)
}

private val StickerPlacement.label get() = if (this == StickerPlacement.LOOSE)
    R.string.trial_sticker_loose else R.string.trial_sticker_mounted

private val List<StickerAttempt>.matches get() = count { it == StickerAttempt.MATCH }

@Composable
private fun TrialGuide(trial: StickerTrial) {
    val last = trial.attempts.lastOrNull()
    val choosing = last == null && !trial.armed && trial.previous.isEmpty()
    val title = when {
        choosing -> R.string.trial_sticker_choose
        trial.armed -> R.string.trial_sticker_waiting
        last == StickerAttempt.OTHER_ID -> R.string.trial_sticker_other
        last == StickerAttempt.UNREADABLE -> R.string.trial_sticker_unreadable
        last == StickerAttempt.NO_RESPONSE -> R.string.trial_sticker_reported
        last == null -> trial.placement.label
        else -> R.string.trial_sticker_match
    }
    val detail = when {
        choosing -> R.string.trial_sticker_intro
        trial.armed -> R.string.trial_sticker_wait_hint
        last == StickerAttempt.OTHER_ID -> R.string.trial_sticker_changed
        last == StickerAttempt.UNREADABLE -> R.string.trial_sticker_read_help
        last == null -> R.string.trial_sticker_compare_hint
        else -> R.string.trial_sticker_next_hint
    }
    Surface(Modifier.fillMaxWidth(), color = Panel, shape = RoundedCornerShape(26.dp)) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!choosing) {
                    val progress = if (trial.armed) R.string.trial_sticker_current else R.string.trial_sticker_progress
                    val number = if (trial.armed) trial.attempts.size + 1 else trial.attempts.size
                    Text(stringResource(progress, stringResource(trial.placement.label), number),
                        color = Lime, fontWeight = FontWeight.SemiBold)
                    AttemptDots(trial.attempts, trial.armed)
                }
                Title(stringResource(title))
                Detail(detail)
            }
            if (trial.armed) StickerSignal()
            if (choosing) {
                Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    StickerPlacement.entries.forEach { placement ->
                        val selected = placement == trial.placement
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                            .background(if (selected) Lime else Moss)
                            .testTag("trial:${placement.name}")
                            .selectable(selected, role = Role.RadioButton) { trial.select(placement) }
                            .heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Icon(if (selected) Icons.Default.Check else Icons.Default.RadioButtonUnchecked,
                                null, tint = if (selected) Night else Fog)
                            Text(stringResource(placement.label), color = if (selected) Night else Cream,
                                fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

/** A resting illustration while listening. It has no animation loop or timing cue. */
@Composable
private fun StickerSignal() {
    Box(Modifier.fillMaxWidth().aspectRatio(300f / 142f).clip(RoundedCornerShape(20.dp)),
        contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            scale(size.width / 300f, pivot = Offset.Zero) {
                val center = Offset(150f, 71f)
                drawRect(Brush.radialGradient(listOf(Moss, Night), center, 158f), size = Size(300f, 142f))
                for (i in 0..2) {
                    val radius = 63f + 21f * i
                    for (start in listOf(-31f, 149f)) {
                        drawArc(Lime.copy(alpha = .85f - i * .28f), start, 62f, false,
                            topLeft = center - Offset(radius, radius), size = Size(2 * radius, 2 * radius),
                            style = Stroke(4f, cap = StrokeCap.Round))
                    }
                }
                drawCircle(Lime.copy(alpha = .10f), 55f, center)
                drawCircle(Night, 45f, center + Offset(0f, 6f))
                drawCircle(Lime.copy(alpha = .52f), 44f, center + Offset(0f, 4f))
                drawCircle(Brush.linearGradient(listOf(Cream, Lime), Offset(128f, 27f), Offset(150f, 78f)),
                    44f, center)
                drawCircle(Night.copy(alpha = .23f), 38f, center, style = Stroke(1.2f))
            }
        }
        Icon(Icons.Default.Nfc, null, modifier = Modifier.fillMaxHeight(.34f).aspectRatio(1f), tint = Night)
    }
}

@Composable
private fun AttemptDots(attempts: List<StickerAttempt>, armed: Boolean = false) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        repeat(StickerTrial.COUNT) { i ->
            val result = attempts.getOrNull(i)
            val color = when (result) {
                StickerAttempt.MATCH -> Lime
                StickerAttempt.UNREADABLE -> Coral
                StickerAttempt.OTHER_ID, StickerAttempt.NO_RESPONSE -> Amber
                null -> Night
            }
            val icon = when (result) {
                StickerAttempt.MATCH -> Icons.Default.Check
                StickerAttempt.OTHER_ID -> Icons.Default.PriorityHigh
                StickerAttempt.UNREADABLE -> Icons.Default.Close
                StickerAttempt.NO_RESPONSE -> Icons.Default.Remove
                null -> null
            }
            val ring = if (armed && i == attempts.size) Modifier.border(2.dp, Lime, CircleShape) else Modifier
            Box(Modifier.weight(1f).aspectRatio(1f).background(color, CircleShape).then(ring),
                contentAlignment = Alignment.Center) {
                if (icon != null) Icon(icon, null, Modifier.fillMaxSize(.8f), tint = Night)
            }
        }
    }
}

internal fun trialAdvice(
    placement: StickerPlacement, attempts: List<StickerAttempt>, previous: List<StickerAttempt>
): Int {
    val all = previous + attempts
    val mounted = if (placement == StickerPlacement.MOUNTED) attempts else previous
    val loose = if (placement == StickerPlacement.LOOSE) attempts else previous
    return when {
        StickerAttempt.OTHER_ID in all -> R.string.trial_sticker_changed
        StickerAttempt.UNREADABLE in all -> R.string.trial_sticker_read_help
        all.matches == 0 -> R.string.trial_sticker_all_faint
        previous.isNotEmpty() && mounted.matches < loose.matches -> R.string.trial_sticker_weaker
        all.matches != all.size -> R.string.trial_sticker_tips
        previous.isNotEmpty() -> R.string.trial_sticker_both
        else -> R.string.trial_sticker_pass
    }
}

@Composable
private fun TrialResults(trial: StickerTrial, onBack: () -> Unit) {
    val attempts = trial.attempts
    val advice = trialAdvice(trial.placement, attempts, trial.previous)
    Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Title(stringResource(R.string.trial_sticker_score, attempts.matches))
        Detail(advice)
    }
    RoundOverview(trial.placement, attempts)
    if (trial.previous.isEmpty()) {
        if (advice == R.string.trial_sticker_pass && trial.placement == StickerPlacement.LOOSE) {
            Detail(R.string.sticker_choose_spot)
        }
        PuckButton(stringResource(if (trial.placement == StickerPlacement.LOOSE)
            R.string.trial_sticker_compare_mounted else R.string.trial_sticker_compare_loose),
            trial::compare, Modifier.testTag("trial:compare"))
    } else {
        RoundOverview(trial.otherPlacement, trial.previous)
    }
    TextButton(onClick = onBack, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("trial:finish")) {
        Text(stringResource(R.string.trial_sticker_back), color = Cream, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun RoundOverview(placement: StickerPlacement, attempts: List<StickerAttempt>) {
    Surface(Modifier.fillMaxWidth(), color = Panel, shape = RoundedCornerShape(24.dp)) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(placement.label), color = Cream, fontSize = 18.sp, lineHeight = 24.sp,
                fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
            AttemptDots(attempts)
            ResultLine(R.string.trial_sticker_matches, attempts.matches, true)
            ResultLine(R.string.trial_sticker_different, attempts.count { it == StickerAttempt.OTHER_ID })
            ResultLine(R.string.trial_sticker_invalid, attempts.count { it == StickerAttempt.UNREADABLE })
            ResultLine(R.string.trial_sticker_manual, attempts.count { it == StickerAttempt.NO_RESPONSE })
        }
    }
}

@Composable
private fun ResultLine(label: Int, count: Int, success: Boolean = false) {
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), color = Fog, fontSize = 15.sp, lineHeight = 20.sp, modifier = Modifier.weight(1f))
        Text(count.toString(), color = when {
            count == 0 -> Fog
            success -> Lime
            else -> Amber
        }, fontSize = 17.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun Detail(text: Int) = Text(stringResource(text), color = Fog, fontSize = 15.sp, lineHeight = 21.sp)

@Composable
private fun Title(text: String) = Text(text, color = Cream, fontSize = 26.sp, lineHeight = 31.sp,
    fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
