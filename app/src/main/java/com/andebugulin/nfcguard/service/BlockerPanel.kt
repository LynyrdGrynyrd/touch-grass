package com.andebugulin.nfcguard.service

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Looper
import android.os.MessageQueue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.ui.GrassPalette
import com.andebugulin.nfcguard.ui.MainActivity
import kotlin.math.roundToInt

/** Only the service dismisses this window, including after a gentle visit is approved. */
internal class BlockerPanel @JvmOverloads constructor(context: Context, private val onTouch: () -> Unit = {}) : FrameLayout(context) {
    private val meadow = BlockerMeadow(context, CORNER_DP).apply { visibility = INVISIBLE }
    private val title = label(R.string.tg_block_title, 32f, GrassPalette.Cream, 12, true)
    private val modes = label(null, 17f, GrassPalette.Lime, 12, true).apply {
        visibility = GONE
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val intention = label(null, 20f, GrassPalette.Cream, 14, true).apply { visibility = GONE }
    private val home = action(R.string.tg_block_home, primary = true) {
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
    }
    private var newTabIn: String? = null
    private val newTab = action(R.string.block_new_tab, primary = false) {
        requireNotNull(newTabIn?.let(AddressBar::newTab))
    }.apply { visibility = GONE }
    private val pause = GentlePauseView(context, fromOverlay = true,
        onStayFocused = { home.performClick() }, requestCheck = onTouch).apply {
        visibility = GONE
    }
    private val instructions = label(R.string.tg_block_instructions, 17f, GrassPalette.Fog, 10)

    private val showMeadow = Runnable { meadow.visibility = VISIBLE }
    /**
     * Drawing the picture for the first time can take a slow phone half a second, and the next cover needs the same
     * thread. So the picture leaves its place empty until the thread has had nothing to do for a while. Android calls
     * this each time it runs out of work.
     */
    private val untilQuiet = MessageQueue.IdleHandler {
        removeCallbacks(showMeadow)
        meadow.visibility != VISIBLE && (!calm || postDelayed(showMeadow, QUIET_MS))
    }

    /** False while another app may be opening. The picture then neither comes nor moves. */
    var calm = true
        set(value) {
            if (field == value) return
            field = value
            meadow.calm = value
            if (!value) removeCallbacks(showMeadow)
        }

    init {
        setBackgroundColor(GrassPalette.Night.toArgb())
        isClickable = true
        val scroller = ScrollView(context).apply {
            isFillViewport = true
            val pad = dp(20)
            setPadding(pad, pad, pad, pad)
            ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                view.setPadding(pad + safe.left, pad + safe.top, pad + safe.right, pad + safe.bottom)
                insets
            }
        }
        val center = FrameLayout(context)
        val column = object : LinearLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val width = minOf(dp(440), MeasureSpec.getSize(widthMeasureSpec))
                super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightMeasureSpec)
            }
        }.apply { orientation = LinearLayout.VERTICAL }
        column.addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(GrassPalette.Panel, CORNER_DP)
            setPadding(0, dp(24), 0, 0)
            addView(label(R.string.tg_block_eyebrow, 14f, GrassPalette.Lime, 0, true))
            ViewCompat.setAccessibilityHeading(title, true)
            addView(title)
            addView(modes)
            addView(intention)
            addView(instructions)
            addView(meadow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        })
        column.addView(home)
        column.addView(newTab)
        column.addView(action(R.string.tg_block_open, primary = false) {
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        })
        column.addView(pause, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = dp(20)
        })
        center.addView(column, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
        scroller.addView(center, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(scroller, LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        Looper.myQueue().addIdleHandler(untilQuiet)
    }

    override fun onDetachedFromWindow() {
        Looper.myQueue().removeIdleHandler(untilQuiet)
        removeCallbacks(showMeadow)
        super.onDetachedFromWindow()
    }

    /** @param newTabIn a browser that can open a new tab from here, see [AddressBar.newTab]. */
    internal fun showReason(
        reason: BlockReason?, newBlock: Boolean = false, site: String? = null, newTabIn: String? = null
    ) {
        if (newBlock) meadow.newBlock()
        val heading = reason?.title(context, site) ?: context.getString(R.string.tg_block_title)
        val details = reason?.details(context).orEmpty()
        if (title.text != heading) title.text = heading
        if (modes.text != details) modes.text = details
        modes.visibility = if (details.isEmpty()) GONE else VISIBLE
        val reminder = reason?.intentions.orEmpty().joinToString("\n") {
            context.getString(R.string.gentle_visit_reminder, it)
        }
        if (intention.text != reminder) intention.text = reminder
        intention.visibility = if (reminder.isBlank()) GONE else VISIBLE
        this.newTabIn = newTabIn
        newTab.visibility = if (newTabIn == null) GONE else VISIBLE
        pause.bind(reason?.takeIf { it.gentle }?.packageName)
        val hint = context.getString(reason?.hint() ?: R.string.tg_block_instructions)
        if (instructions.text != hint) instructions.text = hint
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) onTouch()
        return super.dispatchTouchEvent(event)
    }

    private fun action(id: Int, primary: Boolean, intent: () -> Intent) = Button(context).apply {
        setText(id)
        textSize = 16f
        isAllCaps = false
        typeface = Typeface.DEFAULT_BOLD
        minHeight = dp(54)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        setTextColor(if (primary) GrassPalette.Night.toArgb() else GrassPalette.Cream.toArgb())
        val fill = if (primary) GrassPalette.Lime else GrassPalette.Moss
        background = pressable { rounded(fill, 18) }
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = dp(if (primary) 18 else 12)
        }
        setOnClickListener {
            try {
                context.startActivity(intent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: ActivityNotFoundException) {
                instructions.setText(R.string.tg_block_fallback)
            } catch (_: SecurityException) {
                instructions.setText(R.string.tg_block_fallback)
            }
        }
    }

    private fun label(id: Int?, size: Float, color: Color, margin: Int, bold: Boolean = false) =
        TextView(context).apply {
            if (id != null) setText(id)
            textSize = size
            setTextColor(color.toArgb())
            gravity = Gravity.CENTER
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(20), 0, dp(20), 0)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = dp(margin)
            }
        }

    private fun rounded(color: Color, radius: Int) = GradientDrawable().apply {
        setColor(color.toArgb())
        cornerRadius = dp(radius).toFloat()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    private companion object {
        const val CORNER_DP = 28
        const val QUIET_MS = 300L
    }
}

/** Darker while it is pressed. From Android 12 on, a ripple needs the render thread, which our windows do without. */
internal fun pressable(shape: () -> GradientDrawable) = StateListDrawable().apply {
    addState(intArrayOf(android.R.attr.state_pressed),
        LayerDrawable(arrayOf(shape(), shape().apply { setColor(0x26000000) })))
    addState(intArrayOf(), shape())
}
