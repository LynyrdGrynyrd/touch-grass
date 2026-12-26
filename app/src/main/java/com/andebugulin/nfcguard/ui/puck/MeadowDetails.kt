package com.andebugulin.nfcguard.ui.puck

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import kotlin.math.cos
import kotlin.math.sin

/**
 * Small, local variations for the in-app landscape. Reopening or rotating never
 * rerolls an encounter. The launcher and service keep their static, clock-free art.
 */
internal data class MeadowDetails(
    val morning: Boolean,
    val dusk: Boolean,
    val hillside: Boolean,
    val hare: Boolean
) {
    companion object {
        val Still = MeadowDetails(false, false, false, false)
        const val FIRST_HARE = 5
        fun forVisit(completed: Int, hour: Int) = MeadowDetails(
            morning = hour in 5..9,
            dusk = hour in 17..20,
            hillside = completed > MeadowMilestone.FOX.sessions && completed % 5 == 2,
            hare = completed % 17 == FIRST_HARE
        )
    }
}

private val beads = listOf(Offset(143f, 68f), Offset(150f, 74f), Offset(193f, 47f),
    Offset(187f, 58f), Offset(216f, 76f), Offset(225f, 67f))

/** Beads lean and sway with the leaf underneath. */
internal fun DrawScope.drawDew(angle: Float) {
    for ((index, point) in beads.withIndex()) {
        val radius = if (index % 2 == 0) 3.8f else 2.1f
        val shine = .5f + .5f * cos(angle * 2f + index * 1.6f)
        drawCircle(Color(0x90335434), radius, point + Offset(.3f, .9f))
        drawCircle(Color(0xDE98EEFF), radius, point)
        drawCircle(Color.White, .37f * radius, point - Offset(radius * .35f, radius * .36f),
            alpha = .45f + .55f * shine)
        if (shine > .82f) {
            val glint = point - Offset(radius * .35f, radius * .36f)
            val ray = Offset(0f, 6f * (shine - .82f) / .18f)
            drawLine(Color.White, glint - ray, glint + ray, strokeWidth = .9f)
            val cross = Offset(ray.y * .64f, 0f)
            drawLine(Color.White, glint - cross, glint + cross, strokeWidth = .9f)
        }
    }
}

/** A white hare peers through the tall flowers, then listens to the wind. */
internal fun DrawScope.drawHare(light: Float, angle: Float, welcome: Boolean) {
    val winter = lerp(Color(0xFFD8E8F1), Color(0xFFFFF3D7), light)
    val shadow = lerp(Color(0xFF8DABCB), Color(0xFFDDAC8F), light)
    val ink = Color(0xFF393046)
    val breath = sin(angle * 2f)
    // One small hop, with the shadow staying on the grass as the ears lift.
    val progress = if (welcome) ((angle / TURN - .08f) / .16f).coerceIn(0f, 1f) else 0f
    val lift = 4f * progress * (1f - progress)
    drawOval(Color(0x63232531), Offset(16f + 4f * lift, 98f), Size(34f - 8f * lift, 7f))
    translate(34f, 102f - 9f * lift) {
        drawCircle(winter, 5.2f, Offset(-15f, -7f))
        drawOval(shadow, Offset(-15f, -20f), Size(25f, 21f))
        drawOval(winter, Offset(-12f, -22f - breath), Size(23f, 22f + breath))
        drawOval(shadow, Offset(-12f, -11f), Size(13f, 11f))
        drawOval(winter, Offset(-8f, -4f), Size(13f, 5f))
        translate(4f, -24f - breath) {
            rotate(7f * sin(angle), Offset.Zero) {
                for (side in -1..1 step 2) {
                    val twist = cos(angle * 2f + side)
                    translate(4f * side, -6f) {
                        rotate(side * (18f + twist * twist * twist * 13f - 8f * lift), Offset.Zero) {
                            drawOval(winter, Offset(-4.3f, -19f), Size(8.6f, 21f))
                            drawOval(Color(0xFFF2978A), Offset(-2.4f, -16f), Size(4.8f, 17f))
                        }
                    }
                }
                drawOval(winter, Offset(-11f, -10f), Size(23f, 21f))
                for (side in -1..1 step 2) {
                    val eye = Offset(5.5f * side + 1f, 0f)
                    val blink = (12f * (1f + cos(angle))).coerceIn(.14f, 1f)
                    scale(1f, blink, eye) {
                        drawCircle(ink, 2f, eye)
                        drawCircle(Color.White, .7f, eye - Offset(.5f, .65f))
                    }
                    drawCircle(Color(0xFFFFB7B3), 2.2f, Offset(7.3f * side + 1f, 4f))
                }
                drawOval(ink, Offset(0f, 2.5f), Size(3.5f, 2.3f))
            }
        }
    }
}
