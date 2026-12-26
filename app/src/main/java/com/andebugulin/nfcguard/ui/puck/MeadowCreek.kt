package com.andebugulin.nfcguard.ui.puck

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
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

// At a new milestone, grow the detail during the existing session transition.
internal fun MeadowMilestone.reveal(growth: Float) = (growth - sessions + 1f).coerceIn(0f, 1f)

private val creek by lazy {
    Path().apply {
        moveTo(155f, 83f)
        cubicTo(131f, 95f, 99f, 82f, 82f, 101f)
        cubicTo(51f, 136f, 150f, 130f, 133f, 146f)
        quadraticTo(116f, 161f, 152f, 168f)
        lineTo(218f, 168f)
        cubicTo(173f, 145f, 153f, 157f, 159f, 147f)
        cubicTo(172f, 128f, 73f, 130f, 100f, 105f)
        cubicTo(117f, 88f, 148f, 98f, 155f, 83f)
        close()
    }
}
private val currents by lazy {
    Path().apply {
        moveTo(140f, 89f)
        cubicTo(62f, 95f, 78f, 117f, 95f, 122f)
        moveTo(84f, 121f)
        cubicTo(105f, 134f, 152f, 128f, 147f, 145f)
        moveTo(144f, 148f)
        quadraticTo(132f, 156f, 174f, 161f)
        moveTo(166f, 154f)
        quadraticTo(186f, 157f, 193f, 162f)
    }
}

private val bridgeDeck by lazy {
    Path().apply {
        moveTo(56f, 112f)
        quadraticTo(88f, 82f, 121f, 107f)
        lineTo(121f, 113f)
        quadraticTo(88f, 95f, 56f, 118f)
        close()
    }
}
private val bridgeRail by lazy {
    Path().apply {
        moveTo(57f, 101f)
        quadraticTo(88f, 70f, 120f, 96f)
    }
}

private val waterStones = listOf(Offset(84f, 124f), Offset(95f, 129f), Offset(122f, 144f),
    Offset(158f, 151f), Offset(166f, 148f))
private val reflections = listOf(Offset(116f, 93f), Offset(85f, 111f), Offset(96f, 123f),
    Offset(108f, 128f), Offset(128f, 133f), Offset(148f, 142f), Offset(141f, 150f),
    Offset(164f, 159f), Offset(179f, 162f))

internal fun DrawScope.drawCreek(growth: Float, light: Float, angle: Float) {
    val water = MeadowMilestone.CREEK.reveal(growth)
    if (water <= 0f) return
    val foam = lerp(Color(0xFFB9F7FF), Color(0xFFE8FFF9), light)
    drawPath(creek, Color(0xFF142E32), alpha = .72f * water, style = Stroke(5f))
    drawPath(creek, lerp(Color(0xFF357D9A), Color(0xFF44B4C6), light), alpha = water)
    drawPath(currents, foam, alpha = .45f * water, style = Stroke(1.6f, cap = StrokeCap.Round))
    for ((i, point) in waterStones.withIndex()) {
        val r = if (i % 2 == 0) 4f else 2.8f
        drawOval(Color(0xFF254553), point - Offset(r, r * .6f), Size(2 * r, 1.2f * r), water)
        drawOval(lerp(Color(0xFF47707A), Color(0xFF86B3B0), light),
            point - Offset(.91f * r, r * .8f), Size(1.8f * r, r * .94f), water)
    }
    for ((i, point) in reflections.withIndex()) {
        val t = angle * 2f + i * 2.35f
        val x = point.x + 2f * sin(t)
        val y = point.y + .7f * cos(t)
        drawLine(foam, Offset(x - 2f, y), Offset(x + 2f + i * .4f, y),
            strokeWidth = 1.2f, cap = StrokeCap.Round, alpha = water * (.61f + .39f * sin(t)))
    }
    val bridge = MeadowMilestone.BRIDGE.reveal(growth)
    if (bridge > 0f) scale(bridge, pivot = Offset(89f, 110f)) { drawBridge(light, angle) }
}

private fun DrawScope.drawBridge(light: Float, angle: Float) {
    val wood = lerp(Color(0xFF672F39), Color(0xFF994529), light)
    val sunlit = lerp(Color(0xFFD47D50), Color(0xFFFFAF68), light)
    drawOval(Color(0x48132A2B), Offset(59f, 106f), Size(61f, 12f))
    drawPath(bridgeDeck, wood)
    translate(top = -3f) { drawPath(bridgeDeck, sunlit) }
    for (i in 0..6) {
        val x = 58f + i * 10f
        val y = 85.4f + .013f * (x - 91f) * (x - 91f)
        drawLine(wood, Offset(x, y - 3), Offset(x, y + 13), 2.8f)
        drawLine(sunlit, Offset(x - .6f, y - 2), Offset(x - .6f, y + 9f), .9f)
        if (i == 0 || i == 6) {
            val center = Offset(x, y - 6)
            val glow = (.68f + .16f * sin(angle * 3 + i)) * (1f - light)
            drawCircle(Color(0xFFFFBC58), 14f, center, glow * .23f)
            drawCircle(Color(0xFFFFBC58), 9f, center, glow * .37f)
            drawRect(wood, center - Offset(3f, 4f), Size(6f, 8f))
            drawRect(Color(0xFFFFEE99), center - Offset(2f, 3f), Size(4f, 6f))
            drawLine(wood, center - Offset(4f, 4f), center + Offset(4f, -4f), 2f)
            drawCircle(sunlit, 1.3f, center - Offset(0f, 6f))
        }
    }
    drawPath(bridgeRail, wood, style = Stroke(3f, cap = StrokeCap.Round))
    translate(top = -1f) { drawPath(bridgeRail, sunlit, style = Stroke(1.2f)) }
}

private val cap by lazy {
    Path().apply {
        moveTo(-11f, 0f)
        cubicTo(-11f, -5f, -6f, -12f, 0f, -12f)
        cubicTo(7f, -12f, 12f, -5f, 12f, 0f)
        cubicTo(12f, 4f, -11f, 4f, -11f, 0f)
        close()
    }
}
private val capGradient = Brush.verticalGradient(listOf(Color(0xFFFF9A67), Color(0xFFE13934)), -12f, 2f)
private val porcelain = Color(0xFFFFEDCE)
private fun DrawScope.mushroom(x: Float, y: Float, size: Float, tilt: Float) {
    drawOval(Color(0x55132326), Offset(x - 9 * size, y - 3 * size), Size(18 * size, 6 * size))
    translate(x, y) {
        scale(size, pivot = Offset.Zero) {
            rotate(tilt, Offset.Zero) {
                drawOval(porcelain, Offset(-3.3f, -13f), Size(7f, 14f))
                translate(top = -11f) {
                    drawOval(Color(0xFFAC5546), Offset(-10f, -.4f), Size(21f, 5f))
                    drawPath(cap, capGradient)
                    drawCircle(porcelain, 2.1f, Offset(-3f, -8f))
                    drawCircle(porcelain, 1.8f, Offset(5f, -5f))
                    drawCircle(porcelain, 1.4f, Offset(-7f, -3f))
                    drawCircle(porcelain, 1.1f, Offset(0f, -2f))
                }
            }
        }
    }
}

internal fun DrawScope.drawMushrooms(growth: Float, light: Float, wind: Float) {
    val sprout = MeadowMilestone.MUSHROOMS.reveal(growth)
    if (sprout <= 0f) return
    mushroom(111f, 159f, .72f * sprout, 8f + wind)
    mushroom(227f, 155f, 1.08f * sprout, -9f + wind * 1.5f)
    mushroom(239f, 159f, .68f * sprout, 12f + wind)
    drawOval(lerp(Color(0xFF418071), Color(0xFF99C966), light), Offset(230f, 153f),
        Size(3f, 8f), alpha = sprout)
}
