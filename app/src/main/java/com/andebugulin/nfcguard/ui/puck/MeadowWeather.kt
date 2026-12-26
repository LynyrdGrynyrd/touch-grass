package com.andebugulin.nfcguard.ui.puck

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

private val leaf by lazy {
    Path().apply {
        moveTo(0f, 6f)
        lineTo(-5f, 1f)
        lineTo(-2.5f, .8f)
        lineTo(-4f, -3f)
        lineTo(-1.7f, -2f)
        lineTo(0f, -7f)
        lineTo(1.7f, -2f)
        lineTo(4f, -3f)
        lineTo(2.5f, .8f)
        lineTo(5f, 1f)
        close()
    }
}

private val mountain by lazy {
    Path().apply {
        moveTo(0f, 75f)
        lineTo(60f, 39f)
        lineTo(78f, 48f)
        lineTo(116f, 26f)
        lineTo(184f, 73f)
        lineTo(218f, 46f)
        lineTo(263f, 80f)
        lineTo(313f, 35f)
        lineTo(360f, 63f)
        lineTo(360f, 115f)
        lineTo(0f, 115f)
        close()
    }
}
private val snowcaps by lazy {
    Path().apply {
        moveTo(84f, 45f)
        lineTo(116f, 26f)
        lineTo(157f, 55f)
        lineTo(117f, 36f)
        lineTo(122f, 48f)
        lineTo(109f, 39f)
        lineTo(94f, 48f)
        lineTo(99f, 39f)
        close()
        moveTo(292f, 54f)
        lineTo(313f, 35f)
        lineTo(341f, 52f)
        lineTo(314f, 42f)
        lineTo(308f, 49f)
        lineTo(307f, 45f)
        close()
    }
}

internal fun DrawScope.drawPeaks(colors: MeadowColors, light: Float) {
    drawPath(mountain, lerp(colors.sky, colors.horizon, .42f))
    drawPath(snowcaps, Color(0xFFE5F7FF), .34f + .55f * light)
}

/** Small staggered clusters of blossom or copper leaves along the valley sides. */
internal fun DrawScope.drawOrchard(season: MeadowSeason, light: Float) {
    if (season != MeadowSeason.SPRING && season != MeadowSeason.AUTUMN) return
    val spring = season == MeadowSeason.SPRING
    val shade = if (spring) lerp(Color(0xFF57405F), Color(0xFFD16D87), light)
        else lerp(Color(0xFF502733), Color(0xFFC24E29), light)
    val crown = if (spring) lerp(Color(0xFF936486), Color(0xFFFFBAD0), light)
        else lerp(Color(0xFF955243), Color(0xFFFF9E36), light)
    val highlight = if (spring) Color(0xFFFFDFDA) else Color(0xFFFFCC5A)
    for (i in 0..9) {
        val distance = (i % 5) * 16f
        val x = if (i < 5) distance else 360f - distance
        val y = 39f + distance * .75f + i * 17 % 9
        val r = 16f - distance * .15f
        drawLine(Color(0xFF47332D), Offset(x, y), Offset(x, y + 2.1f * r), r * .22f, alpha = .85f)
        drawCircle(shade, r, Offset(x, y))
        drawCircle(crown, r * .79f, Offset(x - r * .29f, y - r * .53f))
        drawCircle(crown, r * .69f, Offset(x + r * .43f, y - r * .33f))
        drawCircle(highlight, r * .4f, Offset(x - r * .55f, y - r * .73f), .14f + .45f * light)
    }
}

private data class Particle(val x: Float, val start: Float, val scale: Float)
private val particles = Random(96).let { random ->
    List(48) { Particle(random.nextFloat() * 360f, random.nextFloat(), .45f + .55f * random.nextFloat()) }
}

/** Each particle enters and leaves behind the hills at zero opacity. */
internal fun DrawScope.drawWeather(season: MeadowSeason, light: Float, phase: Float) {
    if (season == MeadowSeason.SUMMER) return
    val winter = season == MeadowSeason.WINTER
    val count = if (winter) particles.size else 14
    repeat(count) { i ->
        val seed = particles[i]
        val drop = (seed.start + phase) % 1f
        val angle = drop * TURN + i * .8f
        val x = seed.x + sin(angle) * (if (winter) 6f else 18f)
        val y = 8f + drop * 123f
        val alpha = sin(drop * PI.toFloat()) * (.5f + .5f * light)
        if (winter) {
            drawCircle(Color.White, 1.8f * seed.scale, Offset(x, y), alpha)
        } else {
            translate(x, y) {
                rotate(54f * sin(angle) + 74f, Offset.Zero) {
                    val tilt = .7f + .3f * cos(2f * angle)
                    scale(seed.scale * tilt, seed.scale, Offset.Zero) {
                        if (season == MeadowSeason.SPRING) {
                            drawOval(Color(0xFFFFDBDD), Offset(-2.7f, -5f), Size(5.4f, 10f), alpha)
                        } else {
                            val color = if (i % 2 == 0) Color(0xFFFFEA89) else Color(0xFFFF974A)
                            drawPath(leaf, color, alpha)
                        }
                    }
                }
            }
        }
    }
}
