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
import kotlin.math.sin

private enum class Flower(val petals: Int, val color: Color, val center: Color) {
    DAISY(8, Color(0xFFFFF8DC), Color(0xFFFFBB41)),
    POPPY(5, Color(0xFFFF8975), Color(0xFF643B43)),
    CORNFLOWER(6, Color(0xFFC4B2FF), Color(0xFFFFEA8E)),
    BUTTERCUP(5, Color(0xFFFFDA67), Color(0xFFDC762D))
}

private data class Plant(
    val x: Float,
    val height: Float,
    val tilt: Float,
    val flower: Flower,
    val moveFor: MeadowMilestone? = null,
    val foregroundHeight: Float = height
)

// Alternate sides of the clearing so each new flower has room, even at phone width.
private val meadow = listOf(
    Plant(65f, 58f, 9f, Flower.DAISY, moveFor = MeadowMilestone.BRIDGE, foregroundHeight = 42f),
    Plant(293f, 53f, -8f, Flower.POPPY),
    Plant(38f, 44f, -6f, Flower.BUTTERCUP),
    Plant(324f, 65f, 7f, Flower.DAISY),
    Plant(100f, 39f, 12f, Flower.CORNFLOWER),
    Plant(262f, 36f, -13f, Flower.BUTTERCUP),
    Plant(21f, 66f, -4f, Flower.POPPY),
    Plant(301f, 38f, 10f, Flower.CORNFLOWER),
    Plant(53f, 71f, -6f, Flower.CORNFLOWER),
    Plant(343f, 42f, -10f, Flower.BUTTERCUP),
    Plant(85f, 32f, -8f, Flower.POPPY),
    Plant(282f, 72f, -9f, Flower.DAISY, moveFor = MeadowMilestone.FOX, foregroundHeight = 24f)
)

// Clamp only the drawing. The underlying session total continues to accumulate.
internal fun meadowGrowth(completedSessions: Int): Float =
    completedSessions.coerceIn(0, MeadowMilestone.SKY.sessions).toFloat()

private val stem by lazy {
    Path().apply {
        moveTo(-1.6f, 4f)
        quadraticTo(4f, -28f, -.6f, -60f)
        quadraticTo(7f, -28f, 1.6f, 4f)
        close()
        moveTo(2f, -20f)
        quadraticTo(-12f, -24f, -13f, -38f)
        quadraticTo(-1f, -34f, 2f, -20f)
        moveTo(2f, -31f)
        quadraticTo(5f, -45f, 15f, -46f)
        quadraticTo(12f, -33f, 2f, -31f)
    }
}

/** A bud for the upcoming session grows up from the grass as the previous one opens. */
internal fun DrawScope.drawWildflowers(growth: Float, light: Float, angle: Float) {
    val green = lerp(Color(0xFF70B372), Color(0xFFA6D659), light)
    for ((index, plant) in meadow.withIndex()) {
        val progress = (growth - index).coerceAtMost(1f)
        if (progress <= -1f) break
        // The two daisies settle toward the near edge of the clearing as the
        // fox and bridge arrive. Leave room for the fox to lower its chin at dusk.
        val settled = plant.moveFor?.reveal(growth) ?: 0f
        val drop = plant.height - plant.foregroundHeight
        val height = (plant.height - drop * settled) * (.5f + .5f * progress)
        val opening = ((progress - .35f) / .65f).coerceIn(0f, 1f)
        val breeze = 5.6f * sin(angle * .5f) * sin(2f * angle - plant.x * .019f)
        translate(left = plant.x, top = 164f) {
            rotate(plant.tilt * (1f - settled) + breeze, Offset.Zero) {
                scale(scaleX = height / 60f, scaleY = height / 60f, pivot = Offset.Zero) {
                    drawPath(stem, green)
                }
                translate(top = -height) {
                    val flower = plant.flower
                    val size = (.38f + height / 90f) * (progress + 1f).coerceAtMost(1f)
                    if (opening < 1f) {
                        drawOval(green, Offset(-3.4f * size, -5f * size), Size(6.8f * size, 10f * size))
                        drawCircle(flower.color, 2.5f * size, Offset(0f, -2.5f * size))
                    }
                    if (opening > 0f) {
                        val bloom = opening + .17f * sin(opening * TURN * .5f)
                        scale(size * bloom, pivot = Offset.Zero) { drawBloom(flower) }
                    }
                }
            }
        }
    }
}

private fun DrawScope.drawBloom(flower: Flower) {
    val halfWidth = 23f / flower.petals
    repeat(flower.petals) { i ->
        rotate(i * (360f / flower.petals), Offset.Zero) {
            drawOval(flower.color, Offset(-halfWidth, -10f), Size(halfWidth * 2f, 9f))
        }
    }
    drawCircle(flower.center, 3.5f, Offset.Zero)
    drawCircle(Color(0xAAFFF9DA), .9f, Offset(-1f, -1f))
}
