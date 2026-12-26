package com.andebugulin.nfcguard.service

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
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
internal class BlockerMeadow(context: Context) : View(context) {
    private val scope = CanvasDrawScope()
    private val season = context.meadowSeason()
    private val growth = meadowGrowth(StatsRepository.getInstance(context).log.value.completedPuckSessions)
    private val viewport = Rect()
    private val scroll = ViewTreeObserver.OnScrollChangedListener { updateMotion() }
    private var stopObserving: (() -> Unit)? = null
    private var enabled = false
    private var frame = 0
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }
    private val breeze = ValueAnimator.ofInt(0, BREEZE_FRAMES).apply {
        duration = BREEZE_MILLIS.toLong()
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { frame = it.animatedValue as Int }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnScrollChangedListener(scroll)
        stopObserving = context.observeBlockerMotion {
            enabled = it
            updateMotion()
        }
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnScrollChangedListener(scroll)
        stopObserving?.invoke()
        stopObserving = null
        breeze.cancel()
        super.onDetachedFromWindow()
    }

    private fun updateMotion() {
        if (enabled && isAttachedToWindow && isShown && windowVisibility == VISIBLE &&
            getLocalVisibleRect(viewport)) {
            if (!breeze.isStarted) breeze.start()
        } else {
            breeze.cancel()
            frame = 0
        }
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) updateMotion() else breeze.cancel()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(width, (width * 164f / 360f).roundToInt())
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        updateMotion()
    }

    override fun onDraw(canvas: Canvas) {
        scope.draw(Density(resources.displayMetrics.density), LayoutDirection.Ltr,
            androidx.compose.ui.graphics.Canvas(canvas), Size(width.toFloat(), height.toFloat())) {
            drawMeadowFrame(season, 1f, growth, frame.toFloat() / BREEZE_FRAMES)
        }
    }
}
