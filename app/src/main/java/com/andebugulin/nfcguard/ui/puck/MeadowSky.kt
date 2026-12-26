package com.andebugulin.nfcguard.ui.puck

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private val spectrum = listOf(
    Color(0xFFFF8B77), Color(0xFFFFC56B), Color(0xFFFFED91),
    Color(0xFF8CE692), Color(0xFF81E5FF), Color(0xFFD6AFFA)
)
private val bow by lazy {
    Path().apply {
        moveTo(57f, 91f)
        cubicTo(90f, -17f, 251f, -17f, 287f, 91f)
    }
}
private val spectrumStroke = Stroke(3.8f)
private val curtain by lazy {
    Path().apply {
        moveTo(-12f, 38f)
        cubicTo(72f, -38f, 136f, 101f, 229f, 27f)
        cubicTo(285f, -18f, 312f, 58f, 387f, 28f)
        lineTo(387f, -48f)
        lineTo(-12f, -48f)
        close()
    }
}
private val polarLight = Brush.verticalGradient(
    0f to Color.Transparent, .47f to Color(0xFF4D88FE),
    .82f to Color(0xFF40F9CD), 1f to Color(0xFFBEFFC7), startY = -7f, endY = 53f
)
private val violetLight = Brush.verticalGradient(
    0f to Color.Transparent, .69f to Color(0xFFB492F0),
    1f to Color(0xFFFC8CCC), startY = 5f, endY = 53f
)
private val sparkle by lazy {
    Path().apply {
        for (i in 0..3) {
            val a = i * PI.toFloat() / 2f
            val b = a + PI.toFloat() / 4f
            if (i == 0) moveTo(4f, 0f)
            quadraticTo(1.3f * cos(b), 1.3f * sin(b), 4f * cos(a + PI.toFloat() / 2f), 4f * sin(a + PI.toFloat() / 2f))
        }
    }
}
private val skyLights = listOf(Offset(59f, 13f), Offset(87f, 49f), Offset(117f, 36f),
    Offset(149f, 19f), Offset(222f, 32f), Offset(294f, 23f), Offset(339f, 16f))

internal fun DrawScope.drawCelebrationSky(growth: Float, light: Float, angle: Float) {
    val reveal = MeadowMilestone.SKY.reveal(growth)
    if (reveal <= 0f) return
    if (light < 1f) {
        val dark = (1f - light) * reveal
        translate(-10f * sin(angle), 10f + 3f * cos(angle)) {
            drawPath(curtain, violetLight, alpha = dark * .43f)
        }
        translate(9f * sin(angle), 3f * sin(angle * 2f)) {
            drawPath(curtain, polarLight, alpha = dark * .67f)
        }
        scale(-1f, .78f + .09f * cos(angle), pivot = Offset(180f, 0f)) {
            drawPath(curtain, polarLight, alpha = dark * .38f)
        }
    }
    if (light > 0f) {
        for ((i, color) in spectrum.withIndex()) {
            translate(top = i * 3.35f) {
                drawPath(bow, color, alpha = .72f * reveal * light, style = spectrumStroke)
            }
        }
    }
    for ((i, point) in skyLights.withIndex()) {
        val pulse = .68f + .32f * cos(i + angle * 3f)
        translate(point.x, point.y) {
            scale(pulse, pivot = Offset.Zero) {
                drawPath(sparkle, Color(0xFFFFFBDF), alpha = reveal * pulse)
            }
        }
    }
}
