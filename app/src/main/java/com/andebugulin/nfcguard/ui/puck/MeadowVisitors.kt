package com.andebugulin.nfcguard.ui.puck

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Each detail travels a closed path so the resting composition is also the first frame. */
internal const val TURN = (2 * PI).toFloat()

private val wing by lazy {
    Path().apply {
        moveTo(0f, 0f)
        cubicTo(1f, -7f, 13f, -16f, 14f, -10f)
        cubicTo(15f, -5f, 11f, -1f, 9f, 0f)
        cubicTo(14f, 5f, 8f, 11f, 4f, 7f)
        quadraticTo(2f, 5f, 0f, 0f)
        close()
    }
}
private val forewing by lazy {
    Path().apply {
        moveTo(.8f, -.3f)
        quadraticTo(5f, -8f, 11f, -9.5f)
        quadraticTo(12f, -3f, 7f, -1f)
        close()
    }
}
private val hindwing by lazy {
    Path().apply {
        moveTo(1f, 1f)
        cubicTo(6f, 12f, 14f, -.5f, 1f, 1f)
    }
}
private val antenna by lazy {
    Path().apply {
        moveTo(0f, -3f)
        quadraticTo(1f, -8f, 4f, -9f)
    }
}

private val ink = Color(0xFF282334)
private val pearl = Color(0xFFFFF5D4)
private val lantern = Color(0xFFE5FF77)

/** Fold the two wings independently around the thorax, banking as the insect turns. */
private fun DrawScope.butterfly(x: Float, y: Float, width: Float, flap: Float, tilt: Float, color: Color) {
    translate(x, y) {
        rotate(tilt, Offset.Zero) {
            scale(width, pivot = Offset.Zero) {
                for (side in -1..1 step 2) {
                    val spread = .64f + .33f * sin(flap + side * .14f)
                    scale(side * spread, 1f, Offset.Zero) {
                        drawPath(wing, ink)
                        drawPath(forewing, color)
                        drawPath(hindwing, color)
                        drawLine(ink, Offset(1f, 0f), Offset(10f, -7f), .6f)
                        drawCircle(pearl, .85f, Offset(12.3f, -9.4f))
                        drawCircle(pearl, .6f, Offset(12.2f, -6.6f))
                        drawCircle(pearl, .65f, Offset(8.8f, 5f))
                    }
                    scale(side.toFloat(), 1f, Offset.Zero) {
                        drawPath(antenna, ink, style = Stroke(.7f))
                    }
                }
                drawOval(ink, Offset(-1.15f, -4f), Size(2.3f, 10f))
                drawCircle(ink, 1.4f, Offset(0f, -4f))
            }
        }
    }
}

private fun DrawScope.butterflies(season: MeadowSeason, light: Float, angle: Float, growth: Float) {
    val accent = when (season) {
        MeadowSeason.SPRING -> Color(0xFF70E6FA)
        MeadowSeason.SUMMER -> Color(0xFFFFAC38)
        MeadowSeason.AUTUMN -> Color(0xFF91E7D3)
        MeadowSeason.WINTER -> Color(0xFFE7F9FF)
    }
    // The taller arch is on the left, clear of the sun and the central sprout.
    val rise = (1f - cos(angle)) * .5f
    val arc = 11f * sin(angle) - 18f * sin(2f * angle)
    butterfly(
        89f + arc, 82f - 44f * rise - 7f * sin(3f * angle) -
            20f * MeadowMilestone.BRIDGE.reveal(growth) * (1f - rise),
        light, angle * 14f + .8f, -18f + 36f * sin(2f * angle), accent
    )
    butterfly(
        309f - 15f * sin(angle), 70f - 31f * rise + 5f * sin(3f * angle) -
            15f * MeadowMilestone.FOX.reveal(growth) * (1f - rise),
        .70f * light, angle * 17f + 1.4f, 24f - 30f * sin(angle), pearl
    )
}

private fun DrawScope.fireflies(dark: Float, angle: Float, growth: Float, details: MeadowDetails) {
    repeat(if (details.dusk) 16 else 10) { i ->
        val offset = i * 2.4f
        val drift = angle + offset
        val glow = .6f + .4f * cos(2 * angle + offset)
        val x = 23f + (i * 43) % 72 + 12f * sin(drift)
        val y = 61f + (i * 31) % 60 + 9f * cos(drift) + 4f * sin(drift * 3)
        val clearance = 22f * MeadowMilestone.FOX.reveal(growth)
        // Leave the visiting hare's face and ears clear throughout its hop.
        val left = if (details.hare) 54f + x * .63f else x
        val center = Offset(if (i % 2 == 0) left else 360f - x + clearance * (x / 100f), y)
        val radius = if (i % 3 == 0) 2.3f else 1.5f
        val alpha = glow * dark
        drawCircle(lantern, radius * 5.5f, center, alpha * .07f)
        drawCircle(lantern, radius * 3.5f, center, alpha * .12f)
        drawCircle(lantern, radius * 1.8f, center, alpha * .29f)
        drawCircle(pearl, radius, center, alpha)
    }
}

internal fun DrawScope.drawVisitors(
    season: MeadowSeason, light: Float, angle: Float, growth: Float, details: MeadowDetails
) {
    if (light < 1f || details.dusk) fireflies(if (details.dusk) 1f else 1f - light, angle, growth, details)
    if (light > 0f) butterflies(season, light, angle, growth)
}
