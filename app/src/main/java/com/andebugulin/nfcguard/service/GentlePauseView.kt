package com.andebugulin.nfcguard.service

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.ui.GrassPalette
import kotlin.math.roundToInt

/** Shared by the Android overlay and the recent block card after accessibility HOME. */
internal class GentlePauseView @JvmOverloads constructor(
    context: Context,
    private val fromOverlay: Boolean = false,
    private val onStayFocused: (String) -> Unit = { BlockerService.dismissRecentBlock(it) },
    private val requestCheck: () -> Unit = {}
) : LinearLayout(context) {
    private var app: String? = null
    private var pause: GentleVisits.Pause? = null
    private val retry = Runnable { reset(failed = true) }
    private val tick = Runnable { refresh() }
    private val hint = TextView(context).apply {
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        setText(R.string.gentle_visit_hint)
        setTextColor(GrassPalette.Fog.toArgb())
        textSize = 15f
        gravity = Gravity.CENTER
    }
    private val choices = RadioGroup(context).apply {
        val stacked = resources.configuration.fontScale > 1.3f
        orientation = if (stacked) VERTICAL else HORIZONTAL
        for (length in GentleVisits.Length.entries) {
            val option = RadioButton(context).apply {
                id = generateViewId()
                tag = length
                text = context.getString(R.string.gentle_visit_minutes, length.minutes)
                textSize = 15f
                minHeight = dp(48)
                setTextColor(GrassPalette.Cream.toArgb())
                buttonTintList = ColorStateList.valueOf(GrassPalette.Lime.toArgb())
            }
            addView(option, RadioGroup.LayoutParams(if (stacked) LayoutParams.MATCH_PARENT else 0,
                LayoutParams.WRAP_CONTENT, if (stacked) 0f else 1f))
            if (length == GentleVisits.Length.FIVE) check(option.id)
        }
    }
    private val stay = Button(context).apply {
        setText(R.string.gentle_visit_decline)
        textSize = 16f
        isAllCaps = false
        typeface = Typeface.DEFAULT_BOLD
        minHeight = dp(52)
        setTextColor(GrassPalette.Night.toArgb())
        background = RippleDrawable(ColorStateList.valueOf(0x26000000), GradientDrawable().apply {
            cornerRadius = dp(18).toFloat()
            setColor(GrassPalette.Lime.toArgb())
        }, null)
        visibility = GONE
        setOnClickListener {
            val current = pause ?: return@setOnClickListener
            reset()
            onStayFocused(current.app)
        }
    }
    private val progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 10
        progressTintList = ColorStateList.valueOf(GrassPalette.Lime.toArgb())
        progressBackgroundTintList = ColorStateList.valueOf(GrassPalette.Moss.toArgb())
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = INVISIBLE
    }
    private val action = Button(context).apply {
        setText(R.string.gentle_visit_begin)
        textSize = 16f
        isAllCaps = false
        typeface = Typeface.DEFAULT_BOLD
        minHeight = dp(52)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        setTextColor(GrassPalette.Lime.toArgb())
        background = RippleDrawable(ColorStateList.valueOf(0x26000000), GradientDrawable().apply {
            cornerRadius = dp(18).toFloat()
            setColor(GrassPalette.Night.toArgb())
            setStroke(dp(1), GrassPalette.Lime.toArgb())
        }, null)
        setOnClickListener { advance() }
    }

    init {
        orientation = VERTICAL
        addView(hint, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(choices, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(stay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10)
        })
        addView(progress, LayoutParams(LayoutParams.MATCH_PARENT, dp(18)))
        addView(action, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun bind(packageName: String?) {
        if (app != packageName || pause?.let { BlockerService.remainingPause(it) == null } == true) {
            app = packageName
            reset()
        }
        visibility = if (app == null) GONE else VISIBLE
    }

    private fun advance() {
        val target = app ?: return
        val current = pause
        if (current == null) {
            val option = choices.findViewById<RadioButton>(choices.checkedRadioButtonId)
            val length = option?.tag as? GentleVisits.Length ?: return reset(failed = true)
            pause = BlockerService.beginPause(context, target, fromOverlay, length)
            if (pause == null) return reset(failed = true)
            choices.visibility = GONE
            stay.visibility = VISIBLE
            hint.text = context.getString(R.string.gentle_visit_decide, length.minutes)
            refresh()
        } else if (BlockerService.openVisit(context, current)) {
            pause = null
            stay.visibility = GONE
            action.isEnabled = false
            action.setText(R.string.gentle_visit_entering)
            postDelayed(retry, 3_000)
            requestCheck()
        } else reset(failed = true)
    }

    private fun refresh() {
        val current = pause ?: return
        val remaining = BlockerService.remainingPause(current) ?: return reset()
        val seconds = ((remaining + 999) / 1000).toInt()
        progress.visibility = VISIBLE
        progress.progress = progress.max - seconds
        action.isEnabled = remaining == 0L
        action.setTextColor((if (action.isEnabled) GrassPalette.Lime else GrassPalette.Fog).toArgb())
        if (action.isEnabled) {
            // Announce the choice once. Do not read the entire countdown aloud.
            action.accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
            action.text = context.getString(R.string.gentle_visit_open, current.length.minutes)
        } else {
            action.text = context.getString(R.string.gentle_visit_wait, seconds)
            postDelayed(tick, (remaining - 1) % 1000 + 1)
        }
    }

    private fun reset(failed: Boolean = false) {
        removeCallbacks(tick)
        removeCallbacks(retry)
        pause?.let(BlockerService::cancelPause)
        pause = null
        stay.visibility = GONE
        choices.visibility = VISIBLE
        choices.check(choices.findViewWithTag<RadioButton>(GentleVisits.Length.FIVE).id)
        action.accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_NONE
        action.isEnabled = true
        action.setTextColor(GrassPalette.Lime.toArgb())
        action.setText(R.string.gentle_visit_begin)
        hint.setText(if (failed) R.string.gentle_visit_failed else R.string.gentle_visit_hint)
        progress.visibility = INVISIBLE
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE && pause != null) reset()
    }

    override fun onDetachedFromWindow() {
        reset()
        super.onDetachedFromWindow()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
}
