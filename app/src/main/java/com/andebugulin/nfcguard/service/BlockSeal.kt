package com.andebugulin.nfcguard.service

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import com.andebugulin.nfcguard.ui.GrassPalette
import kotlin.math.PI
import kotlin.math.sin

/** A single lock click and a spray of leaves. Progress 1 is also the reduced-motion frame. */
internal fun DrawScope.drawBlockSeal(progress: Float) {
    val lime = GrassPalette.Lime
    val ink = GrassPalette.Night
    val rise = (progress / .32f).coerceAtMost(1f)
    val snap = ((progress - .23f) / .12f).coerceIn(0f, 1f)
    val burst = ((progress - .30f) / .7f).coerceIn(0f, 1f)
    val spring = 1f - (1f - rise) * (1f - rise) * (1f - rise)
    val pop = sin(PI.toFloat() * rise)
    val glint = sin(PI.toFloat() * burst).coerceAtLeast(0f)
    scale(size.width / 360f, pivot = Offset.Zero) {
        translate(180f, 77f + 13f * (1f - spring)) {
            if (burst > 0f && burst < 1f) {
                val spread = 1f - (1f - burst) * (1f - burst)
                drawCircle(Color.White, 35f + spread * 31f, Offset.Zero,
                    alpha = .6f * (1f - burst), style = Stroke(2.5f - 2f * burst))
                repeat(10) { i ->
                    val radius = 38f + spread * (if (i % 2 == 0) 33f else 22f)
                    rotate(36f * i + 17f * burst, Offset.Zero) {
                        translate(0f, -radius) {
                            rotate(32f + burst * 75f, Offset.Zero) {
                                scale(glint, pivot = Offset.Zero) {
                                    drawOval(if (i % 2 == 0) lime else Color.White,
                                        Offset(-2.7f, -6.5f), Size(5.4f, 13f))
                                }
                            }
                        }
                    }
                }
            }
            scale(.68f + .32f * spring + .12f * pop, pivot = Offset.Zero) {
                drawCircle(ink, 36f, Offset(0f, 4f), alpha = .38f)
                drawCircle(GrassPalette.Panel, 36f, Offset.Zero)
                drawCircle(lime, 33f, Offset.Zero, style = Stroke(2f))
                // The shackle seats into the body before the light travels out.
                translate(0f, -7f * (1f - snap)) {
                    val stroke = Stroke(4.5f, cap = StrokeCap.Round)
                    drawArc(lime, 180f, 180f, false, Offset(-9f, -17f), Size(18f, 18f), style = stroke)
                    drawLine(lime, Offset(-9f, -8f), Offset(-9f, 4f), stroke.width)
                    drawLine(lime, Offset(9f, -8f), Offset(9f, -3f), stroke.width, StrokeCap.Round)
                }
                drawRoundRect(lime, Offset(-15f, -5f), Size(30f, 23f), CornerRadius(6f))
                drawCircle(ink, 3.6f, Offset(0f, 5f))
                drawLine(ink, Offset(0f, 6f), Offset(0f, 11f), 4f, StrokeCap.Round)
            }
        }
    }
}
