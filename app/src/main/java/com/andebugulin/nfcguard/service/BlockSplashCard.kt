package com.andebugulin.nfcguard.service

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.PaintDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.ui.GrassPalette
import kotlin.math.roundToInt

/** No names, personal intentions or actions over the launcher. Details stay in Touch Grass. */
internal class BlockSplashCard @JvmOverloads constructor(
    context: Context, val gentle: Boolean = false
) : FrameLayout(context) {
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    private val meadow = BlockerMeadow(context, CORNER_DP)
    /** A view of its own. Without the render thread, Android ignores the alpha of a window's outermost view. */
    private val card = FrameLayout(context).apply {
        // Not a plain View, which takes all the height it can get.
        addView(FrameLayout(context).apply {
            // Nor does Android draw shadows then. This is how it would draw one for an elevation of 8 dp.
            background = InsetDrawable(PaintDrawable(GrassPalette.Panel.toArgb()).apply {
                setCornerRadius(dp(CORNER_DP).toFloat())
                paint.setShadowLayer(dp(9).toFloat(), 0f, dp(2).toFloat(), 0x38000000)
            }, dp(MARGIN_DP))
            // Kept as a bitmap. Blurring it again would make each frame of the breeze a third longer.
            setLayerType(LAYER_TYPE_SOFTWARE, null)
        }, LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(MARGIN_DP), dp(MARGIN_DP), dp(MARGIN_DP), dp(MARGIN_DP))
            addView(TextView(context).apply {
                setText(if (gentle) R.string.splash_paused else R.string.splash_blocked)
                setTextColor(GrassPalette.Cream.toArgb())
                textSize = 23f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(16), dp(16), 0)
            }, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            addView(TextView(context).apply {
                setText(if (gentle) R.string.splash_visit else R.string.splash_review)
                setTextColor(GrassPalette.Fog.toArgb())
                textSize = 15f
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(3), dp(16), dp(14))
            }, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            addView(meadow, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    }

    init {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        addView(card, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    }

    override fun getAccessibilityClassName(): CharSequence = BlockSplashCard::class.java.name

    fun fadeOut(duration: Long) {
        if (!meadow.motionEnabled || meadow.still) return
        card.animate().alpha(0f).translationY(-dp(6).toFloat()).setDuration(duration).start()
    }

    /** The same block again: undo a fade that has begun and play the lock once more. */
    fun renew() {
        card.animate().cancel()
        card.alpha = 1f
        card.translationY = 0f
        meadow.newBlock()
    }

    override fun onDetachedFromWindow() {
        card.animate().cancel()
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = minOf(dp(316 + 2 * MARGIN_DP), MeasureSpec.getSize(widthMeasureSpec))
        super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightMeasureSpec)
    }

    private companion object {
        const val CORNER_DP = 26
        /** The space to the edges of the screen, which the shadow falls into. */
        const val MARGIN_DP = 16
    }
}
