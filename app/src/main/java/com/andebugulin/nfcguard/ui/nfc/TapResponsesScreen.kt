package com.andebugulin.nfcguard.ui.nfc

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.ui.GrassPalette.Amber
import com.andebugulin.nfcguard.ui.GrassPalette.Cream
import com.andebugulin.nfcguard.ui.GrassPalette.Fog
import com.andebugulin.nfcguard.ui.GrassPalette.Lime
import com.andebugulin.nfcguard.ui.GrassPalette.Line
import com.andebugulin.nfcguard.ui.GrassPalette.Moss
import com.andebugulin.nfcguard.ui.GrassPalette.Night
import com.andebugulin.nfcguard.ui.GrassPalette.Panel
import com.andebugulin.nfcguard.ui.components.ScreenHeader
import com.andebugulin.nfcguard.ui.puck.TAP_RESPONSE_LIMIT
import com.andebugulin.nfcguard.ui.puck.TapOutcome
import com.andebugulin.nfcguard.ui.puck.TapResponse

/** Per direction. Interrupted requests, timeouts and missing access never contribute a speed. */
internal fun List<TapResponse>.confirmedMedian(starting: Boolean): Long? {
    val times = filter { it.outcome == TapOutcome.CONFIRMED && it.starting == starting }
        .map { it.elapsedMs }.sorted()
    if (times.isEmpty()) return null
    val lower = times[(times.size - 1) / 2]
    val upper = times[times.size / 2]
    return lower + (upper - lower) / 2 + (upper - lower) % 2
}

@Composable
internal fun TapResponsesLink(onClick: () -> Unit) {
    Surface(onClick = onClick, modifier = Modifier.fillMaxWidth().testTag("response:open"),
        shape = RoundedCornerShape(20.dp), color = Moss) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Default.Timer, null, tint = Lime)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.response_title), color = Cream,
                    fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold)
                ResponseNote(R.string.response_link)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Fog)
        }
    }
}

@Composable
internal fun TapResponsesScreen(history: List<TapResponse>, onClear: () -> Unit, onBack: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Night).windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 520.dp).fillMaxSize()) {
            ScreenHeader(stringResource(R.string.response_title), onBack)
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Default.Shield, null, tint = Lime, modifier = Modifier.size(22.dp))
                    ResponseNote(R.string.response_safe)
                }
                ResponseSummary(history)
                ResponseNote(R.string.response_scope)
                if (history.isNotEmpty()) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.response_latest), color = Cream, fontSize = 18.sp,
                            modifier = Modifier.weight(1f).semantics { heading() }, fontWeight = FontWeight.Bold)
                        TextButton(onClick = onClear, modifier = Modifier.weight(1.25f, fill = false)
                            .testTag("response:clear").heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.response_clear), color = Lime)
                        }
                    }
                    Surface(color = Panel, shape = RoundedCornerShape(24.dp)) {
                        Column {
                            history.forEachIndexed { i, tap ->
                                if (i > 0) HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = Line)
                                ResponseRow(tap)
                            }
                        }
                    }
                }
                Text(pluralStringResource(R.plurals.response_privacy, TAP_RESPONSE_LIMIT, TAP_RESPONSE_LIMIT),
                    color = Fog, fontSize = 14.sp, lineHeight = 20.sp)
            }
        }
    }
}

@Composable
private fun ResponseNote(label: Int) {
    Text(stringResource(label), color = Fog, fontSize = 15.sp, lineHeight = 21.sp)
}

@Composable
private fun responseTime(ms: Long?) = when (ms) {
    null -> stringResource(R.string.response_none)
    0L -> stringResource(R.string.response_under_ms)
    else -> stringResource(R.string.response_ms, ms)
}

@Composable
private fun ResponseSummary(history: List<TapResponse>) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), color = Moss) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            val confirmed = history.count { it.outcome == TapOutcome.CONFIRMED }
            Text(if (history.isEmpty()) stringResource(R.string.response_empty)
                else pluralStringResource(R.plurals.response_count, history.size, confirmed, history.size),
                color = Cream, fontSize = 25.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite })
            if (history.isEmpty()) {
                ResponseNote(R.string.response_hint)
            } else {
                val singleColumn = LocalDensity.current.fontScale > 1.2f
                listOf(true, false).chunked(if (singleColumn) 1 else 2).forEach { directions ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        directions.forEach { starting ->
                            val ms = history.confirmedMedian(starting)
                            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {},
                                verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                ResponseNote(if (starting) R.string.response_start_median else R.string.response_stop_median)
                                Text(responseTime(ms), color = if (ms != null) Lime else Fog,
                                    fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 26.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ResponseRow(tap: TapResponse) {
    val ok = tap.outcome == TapOutcome.CONFIRMED
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(36.dp).background(Moss, CircleShape), contentAlignment = Alignment.Center) {
            Icon(when {
                !ok -> Icons.Default.Info
                tap.starting -> Icons.Default.PlayArrow
                else -> Icons.Default.Stop
            }, null, tint = if (ok) Lime else Amber, modifier = Modifier.size(21.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val large = LocalDensity.current.fontScale > 1.2f
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(if (tap.starting) R.string.response_start else R.string.response_stop),
                    color = Cream, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, modifier = Modifier.weight(1f))
                if (ok && !large) Text(responseTime(tap.elapsedMs), color = Lime, fontWeight = FontWeight.Bold)
            }
            val note = when (tap.outcome) {
                TapOutcome.TIMED_OUT -> stringResource(R.string.response_timed_out)
                TapOutcome.NEEDS_ACCESS -> stringResource(R.string.response_access)
                TapOutcome.INTERRUPTED -> stringResource(R.string.response_interrupted)
                TapOutcome.CONFIRMED -> if (large) responseTime(tap.elapsedMs) else null
            }
            if (note != null) Text(note, color = if (ok) Lime else Amber, fontSize = 15.sp, lineHeight = 21.sp)
        }
    }
}
