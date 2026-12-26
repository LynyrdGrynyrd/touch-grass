package com.andebugulin.nfcguard.ui.puck

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.ui.GrassPalette
import java.time.LocalTime
import kotlin.math.sin
import kotlin.random.Random

private const val RIPPLE_MILLIS = 1_400

/** Keep the last confirmed light while the service processes a stop request. */
@Composable
internal fun confirmedDaylight(modeId: String?, active: Boolean, stopping: Boolean): Boolean {
    val last = rememberSaveable(modeId) { mutableStateOf(false) }
    if (stopping) return last.value
    SideEffect { last.value = active }
    return active
}

/** The breeze loops independently of the single ripple or greeting on a new scene. */
@Composable
internal fun PuckLandscape(
    daylight: Boolean,
    completedSessions: Int = 0,
    season: MeadowSeason = LocalMeadowSeason.current,
    motion: Boolean = LocalMeadowMotion.current,
    playOnEntry: Boolean = false,
    describeScene: Boolean = !playOnEntry
) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val visible = remember { mutableStateOf(true) }
    // Foreground NFC delivery can briefly pause a visible activity in onNewIntent.
    val moving = motion && visible.value && lifecycle.isAtLeast(Lifecycle.State.STARTED) &&
        systemAllowsMeadowMotion()
    // Read local time only on screen entry, resume or a changed count. No timer, alarm or GPS.
    val details = remember(lifecycle, completedSessions) {
        MeadowDetails.forVisit(completedSessions, LocalTime.now().hour)
    }
    val milestone = MeadowMilestone.latest(completedSessions)
    val modifier = Modifier.fillMaxWidth().aspectRatio(360f / 164f)
        .onGloballyPositioned { visible.value = !it.boundsInWindow().isEmpty }
    val scene = modifier.then(
        if (describeScene && (milestone != null || details.hare)) {
            val discovery = milestone?.let { stringResource(it.label(daylight)) }.orEmpty()
            val visitor = if (details.hare) stringResource(R.string.meadow_hare) else ""
            val description = stringResource(R.string.meadow_art,
                listOf(discovery, visitor).filter { it.isNotEmpty() }.joinToString(". "))
            Modifier.semantics { contentDescription = description }
        } else Modifier
    )
    val cue = remember { Animatable(1f) }
    val entry = remember { Entry(playOnEntry) }
    // The recap consumes playOnEntry after its first composition.
    val welcomeHare = remember(daylight, completedSessions, season) {
        playOnEntry && completedSessions == MeadowDetails.FIRST_HARE
    }
    LaunchedEffect(moving, daylight, completedSessions, season) {
        val play = moving && !entry.skip
        // Returning to the viewport or enabling motion must never replay a tap.
        entry.skip = !moving
        if (play) {
            cue.snapTo(0f)
            cue.animateTo(1f, tween(RIPPLE_MILLIS, easing = LinearEasing))
        } else {
            cue.snapTo(1f)
        }
    }
    if (!moving) {
        Canvas(scene) {
            drawMeadowFrame(season, if (daylight) 1f else 0f, meadowGrowth(completedSessions), 0f, details)
        }
        return
    }

    val light = animateFloatAsState(if (daylight) 1f else 0f, tween(720), label = "Meadow light")
    val growth = animateFloatAsState(meadowGrowth(completedSessions), tween(900), label = "Wildflowers")
    val breeze = if (lifecycle == Lifecycle.State.RESUMED && LocalWindowInfo.current.isWindowFocused) {
        rememberBreeze()
    } else null
    // Only the canvas reads the animation state. Text and accessibility stay stable.
    Canvas(scene) {
        drawMeadowFrame(season, light.value, growth.value, breeze?.value ?: 0f,
            details, welcomeHare, cue.value)
    }
}

private class Entry(playOnEntry: Boolean) {
    var skip = !playOnEntry
}

/** Launcher widgets use a resting bitmap and never start an animation clock. */
internal fun DrawScope.drawPuckLandscape(
    daylight: Boolean,
    completedSessions: Int = 0,
    season: MeadowSeason = currentMeadowSeason()
) {
    drawMeadowFrame(season, if (daylight) 1f else 0f, meadowGrowth(completedSessions), 0f)
}

/** Deterministic artwork on a 360 × 164 grid. Light and phase are fractions, growth is the session count. */
internal fun DrawScope.drawMeadowFrame(
    season: MeadowSeason, light: Float, growth: Float, phase: Float,
    details: MeadowDetails = MeadowDetails.Still,
    welcomeHare: Boolean = false,
    cue: Float = 0f
) {
    val time = if (phase > 0f && phase < 1f) phase else 0f
    val angle = time * TURN
    val wind = sin(angle * .5f) * sin(angle * 2f)
    val colors = season.colors(light)
    scale(size.width / 360f, pivot = Offset.Zero) {
        clipRect(0f, 0f, 360f, 164f) {
            drawSky(light, colors, angle)
            drawCelebrationSky(growth, light, angle)
            if (season == MeadowSeason.WINTER) drawPeaks(colors, light)
            drawMeadow(light, colors, season)
            drawCreek(growth, light, angle)
            if (details.hare) drawHare(light, angle, if (welcomeHare) cue else 0f)
            if (details.hillside) {
                translate(31f, -8f) {
                    scale(.84f, pivot = Offset(261f, 111f)) { drawFox(growth, light, angle) }
                }
            } else drawFox(growth, light, angle)
            drawWeather(season, light, time)
            drawPuck(light, wind, angle, details.morning, cue)
            drawGrass(light, colors, wind)
            drawWildflowers(growth, light, angle)
            drawMushrooms(growth, light, wind)
            drawVisitors(season, light, angle, growth, details)
        }
    }
}

private val stars = Random(45).let { random ->
    List(38) {
        val radius = random.nextFloat() * .9f + .3f
        Offset(random.nextFloat() * 360f, random.nextFloat() * 54f + 8f) to radius
    }
}

private val crescent by lazy {
    Path().apply {
        moveTo(277f, 40f)
        cubicTo(248f, 40f, 253f, 82f, 280f, 72f)
        cubicTo(263f, 71f, 261f, 49f, 277f, 40f)
    }
}

private val birds by lazy {
    Path().apply {
        for (x in listOf(42f, 56f, 78f)) {
            val y = 24f + (x % 9) * 2f
            moveTo(x - 5, y - 2)
            quadraticTo(x - 1, y - 2, x, y + 1)
            quadraticTo(x + 1, y - 2, x + 5, y - 3)
        }
    }
}

private fun DrawScope.drawSky(light: Float, colors: MeadowColors, angle: Float) {
    val horizon = colors.horizon
    drawRect(
        Brush.verticalGradient(
            0f to GrassPalette.Panel,
            .55f to colors.sky,
            1f to horizon, endY = 108f
        ), size = Size(360f, 164f)
    )
    if (light < 1f) {
        stars.forEachIndexed { index, (center, radius) ->
            val brightness = .65f + .25f * sin(angle * 2f + index)
            drawCircle(GrassPalette.Cream, radius, center, alpha = brightness * (1f - light))
        }
        translate(left = 42f * light, top = 48f * light) {
            drawCircle(Color(0xFFFFF6CB), 25f, Offset(273f, 56f), .05f * (1f - light))
            drawPath(crescent, Color(0xFFFFF6CB), alpha = 1f - light)
        }
    }
    if (light > 0f) {
        val sun = Offset(269f - (1f - light) * 25f, 59f + (1f - light) * 48f)
        drawCircle(Brush.radialGradient(listOf(horizon.copy(alpha = .45f * light), Color.Transparent), sun, 72f), 72f, sun)
        drawCircle(Color(0xFFFFF4B5), 24f, sun)
        translate(left = -22f * (1f - light) + 5f * sin(angle), top = 12f * (1f - light)) {
            drawPath(birds, GrassPalette.Night, alpha = light, style = Stroke(1.3f))
        }
    }
}

private fun hill(contour: Path.() -> Unit) = lazy {
    Path().apply {
        moveTo(0f, 164f)
        contour()
        lineTo(360f, 164f)
        close()
    }
}
private val distantHill by hill {
    lineTo(0f, 76f)
    cubicTo(72f, 28f, 128f, 105f, 190f, 80f)
    cubicTo(268f, 43f, 298f, 98f, 360f, 68f)
}
private val ridge by hill {
    lineTo(0f, 58f)
    cubicTo(64f, 64f, 128f, 120f, 202f, 105f)
    cubicTo(311f, 91f, 302f, 53f, 360f, 55f)
}
private val bank by hill {
    lineTo(0f, 98f)
    cubicTo(110f, 62f, 205f, 150f, 360f, 78f)
}
private val field by hill {
    lineTo(0f, 115f)
    cubicTo(125f, 146f, 220f, 65f, 360f, 114f)
}

private fun DrawScope.drawMeadow(light: Float, colors: MeadowColors, season: MeadowSeason) {
    drawPath(distantHill, colors.hill)
    drawPath(ridge, colors.trees)
    drawPath(treeline, colors.trees)
    drawOrchard(season, light)
    drawPath(bank, colors.bank)
    drawPath(field, colors.field)
}

private val treeline by lazy {
    val trees = Random(8)
    val silhouettes = Path()
    repeat(34) {
        val d = trees.nextFloat() * 89
        val x = if (it % 2 == 0) d else 360 - d
        val y = 63f + d * .44f
        val h = trees.nextFloat() * 28 + 12
        silhouettes.apply {
            moveTo(x, y - h)
            lineTo(x + h * .21f, y + 7)
            lineTo(x - h * .21f, y + 7)
            close()
        }
    }
    silhouettes
}

private val side = Brush.horizontalGradient(
    listOf(Color(0xFF689842), Color(0xFFB6DC66), Color(0xFF679441)), 120f, 240f
)

/** The edge and inset follow the same ellipse as the mark on the launcher icon. */
private fun DrawScope.drawPuck(light: Float, wind: Float, angle: Float, morning: Boolean, cue: Float) {
    val shadow = Color(0x48020E09)
    drawOval(shadow, Offset(101f, 111f), Size(160f, 34f))
    drawOval(shadow, Offset(117f, 112f), Size(126f, 28f))
    // A single ripple travels out from the base as the light changes.
    if (cue > 0f && cue < 1f) {
        val radius = 62f + 58f * cue
        drawOval(GrassPalette.Lime, Offset(180f - radius, 116f - radius * .28f),
            Size(radius * 2f, radius * .56f), alpha = .58f * sin(cue * TURN * .5f),
            style = Stroke(2.4f - 1.8f * cue))
    }
    drawRoundRect(side, Offset(120f, 97f), Size(120f, 38f),
        cornerRadius = androidx.compose.ui.geometry.CornerRadius(60f, 20f))
    drawRect(side, Offset(120f, 98f), Size(120f, 18f))
    drawOval(lerp(GrassPalette.Lime, Color(0xFFD9FA87), light), Offset(120f, 78f), Size(120f, 40f))
    drawOval(Color(0xFF345C36), Offset(129f, 84f), Size(102f, 26f))
    // The leaves unfurl as the light returns. Both end states are still.
    scale(scaleX = .96f + .04f * light, scaleY = .84f + .16f * light, pivot = Offset(180f, 101f)) {
        rotate(2.8f * wind, Offset(180f, 101f)) {
            drawSprout()
            if (morning) drawDew(angle)
        }
    }
}

private val sprout by lazy {
    Path().apply {
        moveTo(175f, 100f)
        cubicTo(168f, 69f, 179f, 39f, 198f, 18f)
        cubicTo(207f, 50f, 198f, 80f, 183f, 100f)
        moveTo(168f, 102f)
        cubicTo(142f, 97f, 129f, 75f, 123f, 48f)
        cubicTo(154f, 55f, 166f, 77f, 168f, 102f)
        moveTo(189f, 101f)
        cubicTo(199f, 70f, 217f, 58f, 240f, 53f)
        cubicTo(232f, 86f, 214f, 99f, 189f, 101f)
    }
}
private val veins by lazy {
    Path().apply {
        moveTo(178f, 100f)
        quadraticTo(179f, 70f, 194f, 37f)
        lineTo(183f, 100f)
        moveTo(168f, 102f)
        quadraticTo(158f, 82f, 136f, 64f)
        lineTo(161f, 100f)
        moveTo(189f, 101f)
        quadraticTo(205f, 83f, 226f, 67f)
        lineTo(197f, 100f)
    }
}
private val leafGreen = Brush.verticalGradient(listOf(Color(0xFFF1FFAA), GrassPalette.Lime, Color(0xFF8DC74D)), 18f, 103f)
private fun DrawScope.drawSprout() {
    drawPath(sprout, leafGreen)
    drawPath(veins, Color(0x77558937))
}

// Keep one path per color instead of allocating 140 blades on every animation frame.
private val grass by lazy {
    val blades = List(3) { Path() }
    val random = Random(37)
    repeat(140) {
        val x = random.nextFloat() * 360
        val edge = kotlin.math.abs(x - 180) / 180
        val y = 169f - edge * edge * random.nextFloat() * 45
        val h = (random.nextFloat() * 31f + 6) * (.35f + edge)
        val lean = random.nextFloat() * 22 - 11
        blades.random(random).apply {
            moveTo(x - 2, y)
            quadraticTo(x, y - h * .7f, x + lean, y - h)
            quadraticTo(x + 3, y - h * .4f, x + 2, y)
            close()
        }
    }
    blades
}

private val pollen by lazy {
    val random = Random(11)
    List(18) {
        val x = random.nextFloat() * 106
        val center = Offset(if (it % 2 == 0) x else 360 - x, random.nextFloat() * 42 + 94)
        center to (random.nextFloat() * 1.3f + .6f)
    }
}

private fun DrawScope.drawGrass(light: Float, colors: MeadowColors, wind: Float) {
    drawPath(grass[0], lerp(Color(0xFF10291F), Color(0xFF173E29), light))
    translate(left = 1.5f * wind) { drawPath(grass[1], colors.blades) }
    translate(left = 3f * wind) { drawPath(grass[2], colors.tips) }
    val flecks = lerp(GrassPalette.Lime, GrassPalette.Amber, light)
    for ((center, radius) in pollen) drawCircle(flecks, radius, center)
}
