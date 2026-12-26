package com.andebugulin.nfcguard.ui.puck

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import com.andebugulin.nfcguard.ui.GrassPalette
import kotlin.random.Random

/** A fixed illustration. The sun comes up when focus is being monitored. */
@Composable
internal fun PuckLandscape(daylight: Boolean) {
    Canvas(Modifier.fillMaxWidth().aspectRatio(360f / 164f)) {
        drawPuckLandscape(daylight)
    }
}

/** Shared by Compose and the service overlay, which has no Activity or Compose lifecycle. */
internal fun DrawScope.drawPuckLandscape(daylight: Boolean) {
    scale(size.width / 360f, pivot = Offset.Zero) {
        drawSky(daylight)
        drawMeadow(daylight)
        drawPuck(daylight)
        drawGrass(daylight)
    }
}

private fun DrawScope.drawSky(day: Boolean) {
    val horizon = if (day) Color(0xFFE4E896) else Color(0xFF529487)
    drawRect(
        Brush.verticalGradient(
            0f to GrassPalette.Panel,
            .55f to if (day) Color(0xFF80AC73) else Color(0xFF28534E),
            1f to horizon, endY = 108f
        ), size = Size(360f, 164f)
    )
    val sun = Offset(269f, 59f)
    drawCircle(Brush.radialGradient(listOf(horizon.copy(alpha = .45f), Color.Transparent), sun, 72f), 72f, sun)
    if (day) {
        drawCircle(Color(0xFFFFF4B5), 24f, sun)
        for (x in listOf(42f, 56f, 78f)) {
            val y = 24f + (x % 9) * 2f
            drawPath(Path().apply {
                moveTo(x - 5, y - 2)
                quadraticTo(x - 1, y - 2, x, y + 1)
                quadraticTo(x + 1, y - 2, x + 5, y - 3)
            }, GrassPalette.Night, style = Stroke(1.3f))
        }
    } else {
        drawPath(Path().apply {
            moveTo(277f, 40f)
            cubicTo(248f, 40f, 253f, 82f, 280f, 72f)
            cubicTo(263f, 71f, 261f, 49f, 277f, 40f)
        }, Color(0xFFFFF6CB))
        val stars = Random(45)
        repeat(38) {
            drawCircle(GrassPalette.Cream.copy(alpha = .65f), stars.nextFloat() * .9f + .3f,
                Offset(stars.nextFloat() * 360f, stars.nextFloat() * 54f + 8f))
        }
    }
}

private fun DrawScope.drawMeadow(day: Boolean) {
    fun hill(color: Color, contour: Path.() -> Unit) {
        drawPath(Path().apply {
            moveTo(0f, 164f)
            contour()
            lineTo(360f, 164f)
            close()
        }, color)
    }
    hill(if (day) Color(0xFF89B365) else Color(0xFF3E796C)) {
        lineTo(0f, 76f)
        cubicTo(72f, 28f, 128f, 105f, 190f, 80f)
        cubicTo(268f, 43f, 298f, 98f, 360f, 68f)
    }
    val ridge = if (day) Color(0xFF4B8758) else Color(0xFF265D52)
    hill(ridge) {
        lineTo(0f, 58f)
        cubicTo(64f, 64f, 128f, 120f, 202f, 105f)
        cubicTo(311f, 91f, 302f, 53f, 360f, 55f)
    }
    val trees = Random(8)
    repeat(34) {
        val d = trees.nextFloat() * 89
        val x = if (it % 2 == 0) d else 360 - d
        val y = 63f + d * .44f
        val h = trees.nextFloat() * 28 + 12
        drawPath(Path().apply {
            moveTo(x, y - h)
            lineTo(x + h * .21f, y + 7)
            lineTo(x - h * .21f, y + 7)
            close()
        }, ridge)
    }
    hill(if (day) Color(0xFF316B45) else Color(0xFF18433A)) {
        lineTo(0f, 98f)
        cubicTo(110f, 62f, 205f, 150f, 360f, 78f)
    }
    hill(if (day) Color(0xFF215538) else Color(0xFF13372E)) {
        lineTo(0f, 115f)
        cubicTo(125f, 146f, 220f, 65f, 360f, 114f)
    }
}

/** The edge and inset follow the same ellipse as the mark on the launcher icon. */
private fun DrawScope.drawPuck(day: Boolean) {
    val shadow = Color(0x48020E09)
    drawOval(shadow, Offset(101f, 111f), Size(160f, 34f))
    drawOval(shadow, Offset(117f, 112f), Size(126f, 28f))
    val side = Brush.horizontalGradient(
        listOf(Color(0xFF689842), Color(0xFFB6DC66), Color(0xFF679441)), 120f, 240f
    )
    drawRoundRect(side, Offset(120f, 97f), Size(120f, 38f),
        cornerRadius = androidx.compose.ui.geometry.CornerRadius(60f, 20f))
    drawRect(side, Offset(120f, 98f), Size(120f, 18f))
    drawOval(if (day) Color(0xFFD9FA87) else GrassPalette.Lime, Offset(120f, 78f), Size(120f, 40f))
    drawOval(Color(0xFF345C36), Offset(129f, 84f), Size(102f, 26f))
    // The sprout rises out of the puck.
    drawPath(Path().apply {
        moveTo(175f, 100f)
        cubicTo(168f, 69f, 179f, 39f, 198f, 18f)
        cubicTo(207f, 50f, 198f, 80f, 183f, 100f)
        moveTo(168f, 102f)
        cubicTo(142f, 97f, 129f, 75f, 123f, 48f)
        cubicTo(154f, 55f, 166f, 77f, 168f, 102f)
        moveTo(189f, 101f)
        cubicTo(199f, 70f, 217f, 58f, 240f, 53f)
        cubicTo(232f, 86f, 214f, 99f, 189f, 101f)
    }, Brush.verticalGradient(listOf(Color(0xFFF1FFAA), GrassPalette.Lime, Color(0xFF8DC74D)), 18f, 103f))
    drawPath(Path().apply {
        moveTo(178f, 100f)
        quadraticTo(179f, 70f, 194f, 37f)
        lineTo(183f, 100f)
        moveTo(168f, 102f)
        quadraticTo(158f, 82f, 136f, 64f)
        lineTo(161f, 100f)
        moveTo(189f, 101f)
        quadraticTo(205f, 83f, 226f, 67f)
        lineTo(197f, 100f)
    }, Color(0x77558937))
}

private fun DrawScope.drawGrass(day: Boolean) {
    val random = Random(37)
    val colors = if (day) listOf(0xFF173E29, 0xFF397042, 0xFF7BAE51)
        else listOf(0xFF10291F, 0xFF23543D, 0xFF418058)
    repeat(140) {
        val x = random.nextFloat() * 360
        val edge = kotlin.math.abs(x - 180) / 180
        val y = 169f - edge * edge * random.nextFloat() * 45
        val h = (random.nextFloat() * 31f + 6) * (.35f + edge)
        val lean = random.nextFloat() * 22 - 11
        drawPath(Path().apply {
            moveTo(x - 2, y)
            quadraticTo(x, y - h * .7f, x + lean, y - h)
            quadraticTo(x + 3, y - h * .4f, x + 2, y)
        }, Color(colors.random(random)))
    }
    repeat(26) {
        val x = random.nextFloat() * 106
        val center = Offset(if (it % 2 == 0) x else 360 - x, random.nextFloat() * 48 + 101)
        drawCircle(if (day) GrassPalette.Amber else GrassPalette.Lime, random.nextFloat() * 1.6f + .6f, center)
    }
}
