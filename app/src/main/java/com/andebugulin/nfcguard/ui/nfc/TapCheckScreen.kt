package com.andebugulin.nfcguard.ui.nfc

import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Nfc
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringArrayResource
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
import com.andebugulin.nfcguard.ui.GrassPalette.Moss
import com.andebugulin.nfcguard.ui.GrassPalette.Night
import com.andebugulin.nfcguard.ui.GrassPalette.Panel
import com.andebugulin.nfcguard.ui.components.ScreenHeader
import com.andebugulin.nfcguard.ui.puck.NfcAvailability
import com.andebugulin.nfcguard.ui.puck.PuckButton
import com.andebugulin.nfcguard.ui.puck.openNfcSettings

@Composable
internal fun TapCheckLink(onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.testTag("tap_check_link").fillMaxWidth().heightIn(min = 48.dp)) {
        Icon(Icons.Default.Nfc, null, tint = Lime)
        Spacer(Modifier.width(10.dp))
        Text(stringResource(R.string.practice_link), color = Cream, fontSize = 16.sp)
    }
}

@Composable
internal fun TapCheckScreen(
    result: PracticeResult,
    nfc: NfcAvailability,
    onReset: () -> Unit,
    onBack: () -> Unit,
    antennaOverride: List<AntennaPoint>? = null,
    onTrial: (() -> Unit)? = null,
    onResponses: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val points = antennaOverride ?: remember(context, nfc) { context.reportedAntennas() }
    val zone = remember(points) { searchZone(points, Build.MANUFACTURER, Build.MODEL) }
    val ready = nfc == NfcAvailability.READY
    val headline = when {
        nfc == NfcAvailability.UNAVAILABLE -> R.string.tg_nfc_unavailable
        !ready -> R.string.tg_nfc_off
        result.unreadable -> R.string.tap_no_id
        result.different -> R.string.practice_different
        result.count == 3 -> R.string.practice_good
        result.count == 2 -> R.string.practice_second
        result.count == 1 -> R.string.practice_first
        else -> R.string.practice_ready
    }
    val detail = when {
        nfc == NfcAvailability.UNAVAILABLE -> R.string.tg_nfc_unavailable_hint
        !ready -> R.string.tg_nfc_off_hint
        result.unreadable -> R.string.tap_no_id_help
        result.different -> R.string.practice_changed_detail
        result.count == 3 -> R.string.practice_complete
        result.count > 0 -> R.string.practice_lift
        zone == SearchZone.UPPER -> R.string.practice_upper
        zone == SearchZone.MIDDLE -> R.string.practice_middle
        points.isEmpty() -> R.string.practice_fallback
        else -> R.string.practice_map
    }
    val accent = if (ready && !result.different && !result.unreadable) Lime else Amber
    val count = stringResource(R.string.practice_count, result.count)
    val scroll = rememberScrollState()
    val view = LocalView.current
    var previous by remember { mutableStateOf(result) }
    val wave = remember { Animatable(1f) }
    LaunchedEffect(result) {
        val changed = result != previous
        previous = result
        if (changed) scroll.scrollTo(0)
        if (changed && result.count > 0 && !result.unreadable && ready && view.hasWindowFocus()) {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            wave.snapTo(0f)
            wave.animateTo(1f, tween(600))
        }
    }
    Box(Modifier.fillMaxSize().background(Night).windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 520.dp).fillMaxSize()) {
            ScreenHeader(stringResource(R.string.practice_title), onBack)
            Column(Modifier.fillMaxWidth().verticalScroll(scroll)
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Shield, null, tint = Lime, modifier = Modifier.size(22.dp))
                    Text(stringResource(R.string.practice_safe), color = Fog, fontSize = 15.sp, lineHeight = 21.sp)
                }
                Surface(Modifier.fillMaxWidth(), color = Panel, shape = RoundedCornerShape(26.dp)) {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (ready) {
                                Text(listOfNotNull(result.name, count).joinToString("  ·  "), color = accent,
                                    fontWeight = FontWeight.Bold, fontSize = 15.sp, lineHeight = 20.sp)
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    repeat(3) { i ->
                                        Box(Modifier.weight(1f).height(5.dp)
                                            .background(if (result.count > i) Lime else Moss, CircleShape))
                                    }
                                }
                            }
                            Text(stringResource(headline), color = Cream, fontWeight = FontWeight.Bold,
                                fontSize = 26.sp, lineHeight = 31.sp, modifier = Modifier.semantics { heading() })
                            Text(stringResource(detail), color = Fog, fontSize = 16.sp, lineHeight = 23.sp)
                        }
                        if (ready) {
                            AntennaDiagram(points, zone, result.count, wave)
                            val zones = stringArrayResource(R.array.practice_zones)
                            val where = points.map {
                                zones[(it.y * 3).toInt().coerceIn(0, 2) * 3 + (it.x * 3).toInt().coerceIn(0, 2)]
                            }.distinct().joinToString()
                            val source = when {
                                zone != null -> stringResource(R.string.practice_estimate)
                                points.isEmpty() -> stringResource(R.string.practice_guide)
                                else -> stringResource(R.string.practice_reported) + " · " + where
                            }
                            Text(source,
                                color = Fog, fontSize = 14.sp, lineHeight = 19.sp,
                                modifier = Modifier.align(Alignment.CenterHorizontally))
                        } else if (nfc == NfcAvailability.OFF) {
                            PuckButton(stringResource(R.string.tg_nfc_settings), { context.openNfcSettings() })
                        }
                    }
                }
                if (ready && (result.count > 0 || result.unreadable)) {
                    PuckButton(stringResource(R.string.practice_done), onBack)
                    TextButton(onClick = onReset, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.practice_again), color = Cream)
                    }
                }
                if (ready && onTrial != null) StickerTrialLink(onTrial)
                if (onResponses != null) TapResponsesLink(onResponses)
                if (ready && result.count < 3) {
                    Text(stringResource(R.string.practice_help), color = Cream, fontWeight = FontWeight.Bold,
                        modifier = Modifier.semantics { heading() })
                    Text(stringResource(R.string.practice_tips), color = Fog, fontSize = 15.sp, lineHeight = 21.sp)
                }
            }
        }
    }
}

/** The fallback is a path, never a guessed sensor location. Coordinates face the display. */
@Composable
private fun AntennaDiagram(
    points: List<AntennaPoint>, zone: SearchZone?, count: Int, wave: Animatable<Float, *>
) {
    Canvas(Modifier.fillMaxWidth().aspectRatio(300f / 171f)) {
        scale(size.width / 300f, pivot = Offset.Zero) {
            drawRoundRect(Brush.radialGradient(listOf(Moss, Night), center = Offset(150f, 74f), radius = 144f),
                size = Size(300f,171f), cornerRadius = CornerRadius(20f))
            val radius = CornerRadius(15f)
            drawRoundRect(Night, Offset(113f,11f), Size(74f,149f), radius)
            drawRoundRect(Fog, Offset(113f,11f), Size(74f,149f), radius, style = Stroke(2f))
            drawLine(Fog, Offset(141f,18f),Offset(159f,18f),3f,StrokeCap.Round)
            drawLine(Fog, Offset(138f,153f),Offset(162f,153f),2f,StrokeCap.Round)
            if (zone != null) {
                val origin = Offset(119f, if (zone == SearchZone.UPPER) 24f else 63f)
                val band = Size(62f, 51f)
                drawRoundRect(Lime.copy(alpha = .12f), origin, band, CornerRadius(9f))
                drawRoundRect(Lime, origin, band, CornerRadius(9f),
                    style = Stroke(2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 4f))))
            } else if (points.isEmpty()) {
                for (i in 0..14) drawCircle(Fog.copy(alpha = .65f), 1.5f, Offset(150f, 37f + i * 6.6f))
                for (y in listOf(39f, 85f, 131f)) {
                    drawCircle(Moss, 13f, Offset(150f,y))
                    drawCircle(Lime, 4f, Offset(150f,y))
                }
                drawLine(Lime, Offset(204f, 40f), Offset(204f,130f),2f,StrokeCap.Round)
                for (dx in listOf(-6f,6f)) drawLine(Lime, Offset(204f,130f),Offset(204f+dx,123f),2f,StrokeCap.Round)
            } else points.forEach {
                val center = Offset(113f + it.x * 74f, 11f + it.y * 149f)
                drawCircle(Lime.copy(alpha = .16f),26f,center)
                drawCircle(Lime,17f,center,style = Stroke(1.5f))
                drawCircle(Lime,7f,center)
            }
            val pulse = wave.value
            if (pulse < 1f) drawCircle(Lime.copy(alpha = .6f * (1f - pulse)),50f + pulse * 64f,
                Offset(150f,85f), style = Stroke(3f))
            if (count == 3) translate(208f, 36f) {
                drawCircle(Lime, 14f, Offset.Zero)
                drawLine(Night,Offset(-6f,0f),Offset(-2f,4f),2.5f,StrokeCap.Round)
                drawLine(Night,Offset(-2f,4f),Offset(6f,-5f),2.5f,StrokeCap.Round)
            }
        }
    }
}
