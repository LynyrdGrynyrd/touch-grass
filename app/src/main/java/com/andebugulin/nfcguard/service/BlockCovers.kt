package com.andebugulin.nfcguard.service

import android.content.Context
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.FrameLayout
import androidx.annotation.MainThread
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.view.isVisible
import com.andebugulin.nfcguard.Box
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.ScreenWindow
import com.andebugulin.nfcguard.WindowPlan
import com.andebugulin.nfcguard.data.AppLogger
import com.andebugulin.nfcguard.ui.GrassPalette

/**
 * Opaque windows over the visible parts of blocked apps. They take every touch meant for the app,
 * and let touches through where the split-screen divider lies on top of it.
 *
 * Android does not count this type of window when it works out which apps are in view, so a covered
 * app stays in the window list. An ordinary overlay would hide it and make the cover flicker.
 */
@MainThread
internal class BlockCovers(private val context: Context, private val onTouch: () -> Unit) {

    /** One app can need several rectangles, for example around the notification shade. */
    private data class Key(
        val display: Int, val app: String, val host: String?, val newTabIn: String?, val touchable: Boolean,
        val belowSystem: Boolean = false
    )
    private class Shown(val view: CoverView, val windows: WindowManager, var box: Box, var fades: Boolean)

    private var shown = emptyMap<Key, List<Shown>>()
    private val otherDisplays = HashMap<Int, Context>()

    /**
     * @param belowSystem covers for what the notification shade, the power menu or a dialog about a crash lets through.
     *   These are ordinary overlays, which Android puts above every app and below all three. They take no touch. From
     *   Android 12 on Android drops a tap that would go through one to another app, so one that goes late still costs
     *   that tap.
     * @param explain the cover of an app on its way out has been up for so long that it needs words.
     * @param sentHome our HOME is sending this app away. Its cover then waits while Android slides the app down.
     *   Any other app can leave because a call or an allowed app comes, and the wait would hide that. It has to be
     *   known by now: Android picks the animation when it is told to remove the window, whatever we change later.
     * @param calmIn how long until what they say may be built and drawn. Another app is opening, or a call.
     * @param waiting put them up out of sight and out of reach, because showing them later takes far less time than
     *   a new window. They are never hidden again: that waits for the main thread, which can be busy for seconds.
     * @return false when Android refused one of the windows.
     */
    fun show(
        covers: List<WindowPlan.Cover>, belowSystem: List<WindowPlan.Cover> = emptyList(),
        explain: Boolean = false, sentHome: String? = null, calmIn: Long = 0L, waiting: Boolean = false,
        reason: (app: String) -> BlockReason?
    ): Boolean {
        var complete = true
        val previous = shown
        // Put new windows up before taking old ones down, so nothing shows through in between.
        val low = belowSystem.groupBy { Key(it.display, it.app, it.host, it.newTabIn, touchable = false, belowSystem = true) }.toList()
        shown = (listOf(true, false).flatMap { touchable ->
            covers.groupBy { Key(it.display, it.app, it.host, it.newTabIn, touchable) }.toList()
        } + low).associate { (key, group) ->
            val leaving = group.any { it.leaving }
            val boxes = group.flatMap { if (key.touchable || key.belowSystem) it.area else it.underDivider }
            key to boxes.sortedByDescending { it.size }.mapIndexedNotNull { i, box ->
                val cover = place(key, box, fades = key.app == sentHome, waiting, previous[key]?.getOrNull(i))
                if (cover == null) complete = false
                val says = when {
                    // HOME takes a moment. The card that follows says what happened.
                    i > 0 || !key.touchable || leaving && !explain || waiting -> CoverView.Says.NOTHING
                    // About to close, even if it has yet to shrink.
                    group.all { it.pip } -> CoverView.Says.LOCK
                    else -> CoverView.Says.WORDS
                }
                cover?.view?.say(says, calmIn) { it.showReason(reason(key.app), site = key.host, newTabIn = key.newTabIn) }
                cover
            }
        }
        val kept = shown.values.flatten().toSet()
        previous.values.flatten().filterNot { it in kept }.forEach(::remove)
        return complete
    }

    /**
     * The first window of a process can take a slow phone most of a second, and the first panel another quarter. Later
     * ones take a tenth of that. So have both done before an app waits for them: in a window of one pixel, which
     * nobody can see or touch, and only until its first frame.
     */
    fun warmUp() {
        val view = CoverView(context, onTouch, silent = true)
        val windows = context.getSystemService(WindowManager::class.java)
        val params = params(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, Box(0, 0, 1, 1), fades = false, touchable = false)
        try {
            windows.addView(view, params.apply { alpha = 0f })
        } catch (e: RuntimeException) {
            AppLogger.log("SERVICE", "Warm-up refused: ${e.javaClass.simpleName}")
            return
        }
        view.post {
            runCatching { windows.removeViewImmediate(view) }
            val display = context.resources.displayMetrics
            BlockerPanel(context).run {
                showReason(null)
                measure(View.MeasureSpec.makeMeasureSpec(display.widthPixels, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(display.heightPixels, View.MeasureSpec.EXACTLY))
            }
        }
    }

    /** Takes down what can be seen. */
    fun uncover() {
        shown = shown.mapValues { (_, covers) ->
            covers.partition { it.view.waiting }.let { (waiting, seen) ->
                seen.forEach(::remove)
                waiting
            }
        }
    }

    fun clear() {
        shown.values.flatten().forEach(::remove)
        shown = emptyMap()
    }

    private fun place(key: Key, box: Box, fades: Boolean, waiting: Boolean, current: Shown?): Shown? {
        // With the service's own context Android would put an ordinary overlay above everything too.
        val display = if (key.belowSystem) context.applicationContext else contextFor(key.display) ?: return null
        val type = if (key.belowSystem) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        val params = params(type, box, fades, key.touchable && !waiting).apply { if (waiting) alpha = 0f }
        return try {
            if (current != null) {
                if (current.box != box || current.fades != fades || current.view.waiting != waiting) {
                    current.view.waiting = waiting
                    current.windows.updateViewLayout(current.view, params)
                    current.box = box
                    current.fades = fades
                }
                current
            } else {
                val view = CoverView(display, onTouch, silent = key.belowSystem).apply {
                    this.waiting = waiting
                    addOnAttachStateChangeListener(CoversUp)
                }
                val windows = display.getSystemService(WindowManager::class.java)
                windows.addView(view, params)
                Shown(view, windows, box, fades)
            }
        } catch (e: RuntimeException) {
            // The accessibility service or the display went away. The next check tries again.
            AppLogger.log("SERVICE", "Cover refused: ${e.javaClass.simpleName}")
            null
        }
    }

    private fun remove(cover: Shown) {
        // removeView would only ask the main thread to do it later, and that thread can be busy for seconds.
        runCatching { cover.windows.removeViewImmediate(cover.view) }
    }

    private fun contextFor(display: Int): Context? {
        if (display == ScreenWindow.MAIN_DISPLAY) return context
        return otherDisplays[display] ?: context.getSystemService(DisplayManager::class.java).getDisplay(display)
            ?.let(context::createDisplayContext)?.also { otherDisplays[display] = it }
    }

    private fun params(type: Int, box: Box, fades: Boolean, touchable: Boolean) = WindowManager.LayoutParams(
        box.right - box.left, box.bottom - box.top, box.left, box.top, type,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            if (touchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
        PixelFormat.OPAQUE
    ).apply {
        // Window bounds are absolute, so START would mirror them in right-to-left languages.
        gravity = Gravity.TOP or Gravity.LEFT
        if (fades) windowAnimations = R.style.BlockCoverLeaving
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) setCanPlayMoveAnimation(false)
    }
}

/**
 * A plain dark surface, because every millisecond until it is on the screen counts. What it says follows:
 * the panel, or only the lock when there is no room for words. Building the panel takes far longer than
 * drawing this, and Android shows a new window only once the main thread has reported its first frame.
 */
internal class CoverView(
    context: Context, private val onTouch: () -> Unit, private val silent: Boolean = false
) : FrameLayout(context) {
    enum class Says { NOTHING, LOCK, WORDS }

    private val scope = CanvasDrawScope()
    private var panel: BlockerPanel? = null
    private var says = Says.NOTHING
    private var fill: (BlockerPanel) -> Unit = {}
    private var marked = false
    private var ready = false
    private var calm = true

    private val getReady = Runnable {
        ready = true
        update()
    }
    private val calmDown = Runnable {
        calm = true
        update()
    }

    /** Up but not shown yet. Screen readers are not told about it either. */
    var waiting = false
        set(value) {
            if (field == value) return
            field = value
            importantForAccessibility =
                if (value) IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else IMPORTANT_FOR_ACCESSIBILITY_AUTO
            if (!value && isAttachedToWindow) waitForFirstFrame()
        }

    override fun sendAccessibilityEventUnchecked(event: AccessibilityEvent) {
        if (!waiting && !silent) super.sendAccessibilityEventUnchecked(event)
    }

    private fun waitForFirstFrame() {
        ready = false
        removeCallbacks(getReady)
        postDelayed(getReady, FIRST_FRAME_MS)
    }

    init {
        setBackgroundColor(GrassPalette.Night.toArgb())
        setWillNotDraw(false)
        if (silent) importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        waitForFirstFrame()
    }

    /**
     * Words need room. Without it they turn into the lock. They also take the main thread and the display longer than
     * an app needs to open, so new ones wait for [calmIn].
     */
    fun say(says: Says, calmIn: Long = 0L, fill: (BlockerPanel) -> Unit) {
        this.says = says
        this.fill = fill
        calm = calmIn == 0L
        removeCallbacks(calmDown)
        if (!calm) postDelayed(calmDown, calmIn)
        if (ready) update()
    }

    private fun update() {
        val roomy = minOf(layoutParams.width, layoutParams.height) >= PANEL_DP * resources.displayMetrics.density
        val fits = says == Says.WORDS && roomy
        val words = fits && (calm || panel?.isVisible == true)
        if (words) fill(panel ?: addPanel())
        panel?.isVisible = words
        panel?.calm = calm
        val mark = says != Says.NOTHING && !fits
        if (mark != marked) invalidate()
        marked = mark
    }

    private fun addPanel() = BlockerPanel(context, onTouch).also {
        panel = it
        addView(it)
        it.requestApplyInsets()
    }

    /** The panel reports its own touches. */
    @Suppress("ClickableViewAccessibility") // Touches end here. There is nothing to press.
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) onTouch()
        return true
    }

    override fun onDraw(canvas: Canvas) {
        if (!marked) return
        val density = resources.displayMetrics.density
        // The seal is drawn on a 360-unit wide stage, centered on (180, 77) with a radius of 36.
        val radius = minOf(36f * density, minOf(width, height) * .3f)
        val zoom = radius / 36f
        scope.draw(Density(density), LayoutDirection.Ltr,
            androidx.compose.ui.graphics.Canvas(canvas), Size(360f * zoom, 154f * zoom)) {
            translate(width / 2f - 180f * zoom, height / 2f - 77f * zoom) { drawBlockSeal(1f) }
        }
    }

    private companion object {
        /** Smaller than this and the panel's text would need scrolling to be read at all. */
        const val PANEL_DP = 280
        const val FIRST_FRAME_MS = 100L
    }
}
