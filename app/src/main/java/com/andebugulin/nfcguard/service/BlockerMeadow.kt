package com.andebugulin.nfcguard.service

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import android.view.animation.LinearInterpolator
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.andebugulin.nfcguard.data.StatsRepository
import com.andebugulin.nfcguard.ui.puck.BREEZE_FRAMES
import com.andebugulin.nfcguard.ui.puck.BREEZE_MILLIS
import com.andebugulin.nfcguard.ui.puck.drawMeadowFrame
import com.andebugulin.nfcguard.ui.puck.meadowGrowth
import com.andebugulin.nfcguard.ui.puck.meadowSeason
import com.andebugulin.nfcguard.ui.puck.observeBlockerMotion
import kotlin.math.roundToInt

/**
 * The lock closes once for each block, while the breeze dies down. Then the picture stays as it is: a cover can be up
 * for as long as the blocked app is open. The service window has no Compose lifecycle, so the view ties it to itself.
 */
internal class BlockerMeadow(context: Context, private val cornerDp: Int = 26) : View(context) {
    private val scope = CanvasDrawScope()
    private val season = context.meadowSeason()
    private val growth = meadowGrowth(StatsRepository.getInstance(context).log.value.completedPuckSessions)
    private val viewport = Rect()
    private val corners = Path()
    private val scroll = ViewTreeObserver.OnScrollChangedListener { updateMotion() }
    private var stopObserving: (() -> Unit)? = null
    /** False while another app may be opening. What is left of the movement is skipped then. */
    var calm = true
        set(value) {
            if (field == value) return
            field = value
            updateMotion()
        }
    var motionEnabled = false
        private set
    /** Drawn on the main thread, which the next cover needs too. So a slow phone gets fewer frames, or only the last. */
    private var restUntil = 0L
    private var frameBegan = 0L
    private var slowFrames = 0
    var still = SystemClock.elapsedRealtime() < stillUntil
        private set
    /** 0 until the lock has begun to close. */
    private var frame = 0
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }
    private val closing = ValueAnimator.ofInt(0, LAST_FRAME).apply {
        duration = CLOSING_MS
        interpolator = LinearInterpolator()
        addUpdateListener {
            val now = SystemClock.uptimeMillis()
            val next = it.animatedValue as Int
            if (slowFrames >= MAX_SLOW_FRAMES) stop()
            else if (next != frame && (now >= restUntil || next == LAST_FRAME)) {
                frameBegan = now
                frame = next
            }
        }
    }

    private fun stop() {
        still = true
        stillUntil = SystemClock.elapsedRealtime() + STILL_MS
        updateMotion()
    }

    private fun finish() {
        closing.cancel()
        frameBegan = 0L
        frame = LAST_FRAME
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnScrollChangedListener(scroll)
        stopObserving = context.observeBlockerMotion {
            motionEnabled = it
            if (it) updateMotion() else finish()
        }
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnScrollChangedListener(scroll)
        stopObserving?.invoke()
        stopObserving = null
        finish()
        super.onDetachedFromWindow()
    }

    fun newBlock() {
        if (!motionEnabled || still) return
        closing.cancel()
        frame = 0
        updateMotion()
    }

    private fun updateMotion() {
        if (!calm) {
            // Without a last frame, which would take as long as the others.
            closing.cancel()
            frameBegan = 0L
        } else if (motionEnabled && !still && isAttachedToWindow && isShown && windowVisibility == VISIBLE &&
            getLocalVisibleRect(viewport)) {
            if (frame == 0 && !closing.isStarted) closing.start()
            else if (!closing.isStarted) finish()
        } else if (still || closing.isStarted) finish()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) updateMotion() else finish()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(width, resolveSize((width * 164f / 360f).roundToInt(), heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        updateMotion()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        // Our windows are drawn without the render thread, and only that can cut a view to its parent's outline.
        val radius = cornerDp * resources.displayMetrics.density
        corners.rewind()
        corners.addRoundRect(0f, -radius, w.toFloat(), h.toFloat(), radius, radius, Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.clipPath(corners)
        // Keep the lock centered when large type leaves less space on a landscape display.
        canvas.translate(0f, (height - width * 164f / 360f) * .5f)
        scope.draw(Density(resources.displayMetrics.density), LayoutDirection.Ltr,
            androidx.compose.ui.graphics.Canvas(canvas), Size(width.toFloat(), height.toFloat())) {
            val progress = frame.toFloat() / LAST_FRAME
            // The end of the loop, where the wind drops to nothing.
            drawMeadowFrame(season, 1f, growth, 1f - (LAST_FRAME - frame).toFloat() / BREEZE_FRAMES, cue = progress)
            drawBlockSeal(progress)
        }
        if (frameBegan == 0L) return
        // Android waits for a buffer before it calls this, and that can take longer than the picture.
        val end = SystemClock.uptimeMillis()
        val took = end - frameBegan
        frameBegan = 0L
        slowFrames = if (took > SLOW_FRAME_MS) slowFrames + 1 else maxOf(0, slowFrames - 1)
        // At most half of the time.
        restUntil = end + took
    }

    private companion object {
        /** Three frames of a 60 Hz screen. With the rests, the lock closes at 10 pictures a second, which no longer looks smooth. */
        const val SLOW_FRAME_MS = 50L
        /** More than the quick ones. A single one can be an accident. */
        const val MAX_SLOW_FRAMES = 3
        /** The next picture often comes soon after, on a phone that is just as busy. */
        const val STILL_MS = 60_000L
        const val CLOSING_MS = 1_200L
        const val LAST_FRAME = (BREEZE_FRAMES * CLOSING_MS / BREEZE_MILLIS).toInt()
        var stillUntil = 0L
    }
}
