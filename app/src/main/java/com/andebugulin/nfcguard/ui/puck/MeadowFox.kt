package com.andebugulin.nfcguard.ui.puck

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import kotlin.math.cos
import kotlin.math.sin

private val tail by lazy {
    Path().apply {
        moveTo(0f, 5f)
        cubicTo(16f, -7f, 30f, 4f, 42f, -20f)
        cubicTo(53f, 3f, 27f, 17f, 2f, 13f)
        close()
    }
}
private val brushTip by lazy {
    Path().apply {
        moveTo(42f, -20f)
        quadraticTo(48f, -7f, 39f, 2f)
        lineTo(34f, 1f)
        lineTo(35f, -2f)
        lineTo(29f, -3f)
        lineTo(30f, -8f)
        quadraticTo(37f, -11f, 42f, -20f)
        close()
    }
}
private val head by lazy {
    Path().apply {
        moveTo(-20f, 4f)
        cubicTo(-16f, -2f, -15f, -12f, 0f, -12f)
        cubicTo(15f, -12f, 16f, -2f, 20f, 4f)
        quadraticTo(17f, 8f, 10f, 10f)
        lineTo(13f, 11f)
        quadraticTo(7f, 12f, 0f, 16f)
        quadraticTo(-7f, 12f, -13f, 11f)
        lineTo(-10f, 10f)
        quadraticTo(-17f, 8f, -20f, 4f)
        close()
    }
}
private val muzzle by lazy {
    Path().apply {
        moveTo(-20f, 4f)
        quadraticTo(-12f, 0f, 0f, 10f)
        quadraticTo(12f, 0f, 20f, 4f)
        quadraticTo(17f, 8f, 10f, 10f)
        lineTo(13f, 11f)
        quadraticTo(7f, 12f, 0f, 16f)
        quadraticTo(-7f, 12f, -13f, 11f)
        lineTo(-10f, 10f)
        quadraticTo(-17f, 8f, -20f, 4f)
        close()
    }
}
private val pointedEar by lazy {
    Path().apply {
        moveTo(-6f, 2f)
        quadraticTo(-5f, -4f, 5f, -14f)
        quadraticTo(8f, -4f, 6f, 6f)
        close()
    }
}
private val closedEye by lazy {
    Path().apply {
        moveTo(4f, 0f)
        quadraticTo(7f, 3.6f, 10f, 0f)
    }
}
private val russet = Color(0xFFBD4925)
private val umber = Color(0xFF3B2429)
private val milk = Color(0xFFFFF4DA)
private val lidStroke = Stroke(1.6f, cap = StrokeCap.Round)

/** Hips stay planted. The brush swings from its root, the ears swivel independently,
 * and the fox lowers its chin and closes its eyes at dusk. */
internal fun DrawScope.drawFox(growth: Float, light: Float, angle: Float) {
    val arrival = MeadowMilestone.FOX.reveal(growth)
    if (arrival <= 0f) return
    val coat = lerp(Color(0xFFEC6932), Color(0xFFFF8C3A), light)
    val breath = .6f * sin(2f * angle)
    val flick = cos(2f * angle)
    val sleepy = 1f - light
    val blink = (1f - 22f * (1f + cos(angle * 2f))).coerceAtLeast(0f)
    val open = light * (1f - blink)
    translate(261f, 111f) {
        scale(arrivalScale(arrival), pivot = Offset.Zero) {
            drawOval(Color(0x50211324), Offset(-22f, -5f), Size(60f, 9f))
            translate(10f, -15f) {
                rotate(-6f + (4f + 5f * light) * sin(angle), Offset.Zero) {
                    drawPath(tail, russet)
                    drawPath(brushTip, milk)
                }
            }
            drawOval(russet, Offset(-11f, -33f - breath), Size(37f, 33f + breath))
            drawOval(coat, Offset(-14f, -35f - breath), Size(29f, 34f + breath))
            drawOval(milk, Offset(-9f, -33f - breath), Size(18f, 28f + breath))
            for (side in -1..1 step 2) {
                drawOval(umber, Offset(side * 6f - 3.6f, -6f), Size(7.2f, 6f))
            }
            translate(-1f, -34f + sleepy * 9f - breath) {
                rotate(-7f + 8f * sleepy + 5f * sin(angle), Offset.Zero) {
                    for (side in -1..1 step 2) {
                        scale(side.toFloat(), 1f, Offset.Zero) {
                            translate(11f, -6f) {
                                rotate(17f * sleepy + 15f * flick * flick * flick * side,
                                    Offset.Zero) {
                                    drawPath(pointedEar, coat)
                                    scale(.63f, pivot = Offset.Zero) { drawPath(pointedEar, umber) }
                                }
                            }
                        }
                    }
                    drawPath(head, coat)
                    drawPath(muzzle, milk)
                    for (side in -1..1 step 2) {
                        scale(side.toFloat(), 1f, Offset.Zero) {
                            if (open < .28f) {
                                drawPath(closedEye, umber, style = lidStroke)
                            } else {
                                scale(1f, open, Offset(7.6f, .7f)) {
                                    drawOval(umber, Offset(5.8f, -2.2f), Size(4.3f, 5.8f))
                                    drawCircle(milk, .85f, Offset(7.4f, -.55f))
                                }
                            }
                        }
                    }
                    drawOval(umber, Offset(-2.7f, 7.6f), Size(5.4f, 4.2f))
                }
            }
        }
    }
}

private fun arrivalScale(value: Float) = value + .12f * sin(value * TURN * .5f)
