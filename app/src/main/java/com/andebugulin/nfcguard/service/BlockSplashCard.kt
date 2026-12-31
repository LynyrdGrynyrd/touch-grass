package com.andebugulin.nfcguard.service

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.ui.GrassPalette
import kotlin.math.roundToInt

/** No names, personal intentions or actions over the launcher. Details stay in Touch Grass. */
internal class BlockSplashCard @JvmOverloads constructor(
    context: Context, val gentle: Boolean = false
) : LinearLayout(context) {
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    private val meadow = BlockerMeadow(context)

    init {
        orientation = VERTICAL
        background = GradientDrawable().apply {
            setColor(GrassPalette.Panel.toArgb())
            cornerRadius = dp(26).toFloat()
        }
        clipToOutline = true
        elevation = dp(8).toFloat()
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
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
    }

    override fun getAccessibilityClassName(): CharSequence = BlockSplashCard::class.java.name

    fun fadeOut(duration: Long) {
        if (meadow.motionEnabled) animate().alpha(0f).translationY(-dp(6).toFloat()).setDuration(duration).start()
    }

    /** The same block again: undo a fade that has begun and play the lock once more. */
    fun renew() {
        animate().cancel()
        alpha = 1f
        translationY = 0f
        meadow.newBlock()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = minOf(dp(316), (MeasureSpec.getSize(widthMeasureSpec) - dp(32)).coerceAtLeast(0))
        super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightMeasureSpec)
    }
}
