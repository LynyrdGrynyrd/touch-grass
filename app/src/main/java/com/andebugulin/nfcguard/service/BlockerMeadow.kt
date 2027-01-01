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

/** The non-focusable service window has no Compose lifecycle. Tie its breeze to this view. */
internal class BlockerMeadow(context: Context, private val cornerDp: Int = 26) : View(context) {
    private val scope = CanvasDrawScope()
    private val season = context.meadowSeason()
    private val growth = meadowGrowth(StatsRepository.getInstance(context).log.value.completedPuckSessions)
    private val viewport = Rect()
    private val corners = Path()
    private val scroll = ViewTreeObserver.OnScrollChangedListener { updateMotion() }
    private var stopObserving: (() -> Unit)? = null
    var motionEnabled = false
        private set
    // Share the breeze clock, but play the snap just once, including across scrolls and motion changes.
    private val entranceFrames = BREEZE_FRAMES * 1_200 / BREEZE_MILLIS
    private var entering = true
    /** Drawn on the main thread, which the next cover needs too. So a slow phone gets fewer frames. */
    private var restUntil = 0L
    private var frame = 0
        set(value) {
            if (field == value) return
            if (value >= entranceFrames) entering = false
            field = value
            invalidate()
        }
    private val breeze = ValueAnimator.ofInt(0, BREEZE_FRAMES).apply {
        duration = BREEZE_MILLIS.toLong()
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { if (SystemClock.uptimeMillis() >= restUntil) frame = it.animatedValue as Int }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnScrollChangedListener(scroll)
        stopObserving = context.observeBlockerMotion {
            motionEnabled = it
            if (!motionEnabled) {
                entering = false
                invalidate()
            }
            updateMotion()
        }
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnScrollChangedListener(scroll)
        stopObserving?.invoke()
        stopObserving = null
        entering = false
        breeze.cancel()
        super.onDetachedFromWindow()
    }

    fun newBlock() {
        if (motionEnabled && breeze.isStarted) {
            entering = true
            restUntil = 0L
            breeze.currentPlayTime = 0L
            invalidate()
        }
    }

    private fun updateMotion() {
        if (motionEnabled && isAttachedToWindow && isShown && windowVisibility == VISIBLE &&
            getLocalVisibleRect(viewport)) {
            if (!breeze.isStarted) breeze.start()
        } else {
            if (breeze.isStarted) entering = false
            breeze.cancel()
            frame = 0
        }
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) updateMotion() else {
            entering = false
            breeze.cancel()
        }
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
        val start = SystemClock.uptimeMillis()
        canvas.clipPath(corners)
        // Keep the lock centered when large type leaves less space on a landscape display.
        canvas.translate(0f, (height - width * 164f / 360f) * .5f)
        scope.draw(Density(resources.displayMetrics.density), LayoutDirection.Ltr,
            androidx.compose.ui.graphics.Canvas(canvas), Size(width.toFloat(), height.toFloat())) {
            val progress = if (entering) frame.toFloat() / entranceFrames else 1f
            drawMeadowFrame(season, 1f, growth, frame.toFloat() / BREEZE_FRAMES, cue = progress)
            drawBlockSeal(progress)
        }
        // At most half of the time while the lock closes, and then a quarter.
        val end = SystemClock.uptimeMillis()
        restUntil = end + (end - start) * if (entering) 1 else 3
    }
}
