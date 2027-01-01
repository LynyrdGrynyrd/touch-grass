package com.andebugulin.nfcguard.service

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.hardware.HardwareBuffer
import android.hardware.display.DisplayManager
import android.os.Binder
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.view.SurfaceControl
import android.view.SurfaceControlViewHost
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.annotation.MainThread
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.toArgb
import com.andebugulin.nfcguard.ScreenWindow
import com.andebugulin.nfcguard.data.AppLogger
import com.andebugulin.nfcguard.ui.GrassPalette

/**
 * TRIAL, never merge. A plain cover inside the blocked app's own window. Android draws it wherever it draws that window,
 * also where the window list does not have the app. So it can't lie over anything else. An invisible view on it takes the
 * touches.
 */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
@MainThread
internal class CardCovers(private val service: AccessibilityService) {
    private class Card(val surface: SurfaceControl, var since: Long) {
        var touch: SurfaceControlViewHost? = null
    }

    private val cards = LinkedHashMap<Int, Card>()

    /** Android lists the views that take the touches as windows of their own. */
    val ownWindows get() = cards.values.mapNotNullTo(HashSet()) { it.touch?.view?.createAccessibilityNodeInfo()?.windowId }

    /** Null when Android has no memory for it. */
    private val colour: HardwareBuffer? by lazy {
        Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888).apply { eraseColor(GrassPalette.Night.toArgb()) }
            .copy(Bitmap.Config.HARDWARE, false)?.hardwareBuffer
    }

    /**
     * @param blocked the windows to cover now.
     * @param isNew Android can have given the window a new surface while the list did not have it, without our cover.
     * @param keep whether the app of a window that the list does not have now is still blocked.
     */
    fun show(blocked: Set<Int>, isNew: (window: Int) -> Boolean, keep: (window: Int) -> Boolean) {
        val now = SystemClock.elapsedRealtime()
        val new = blocked - cards.keys
        for (window in blocked) {
            val card = cards[window]?.also { if (isNew(window)) it.since = now } ?: Card(surface() ?: return, now).also { cards[window] = it }
            // Android 14 does not tell when the window has no surface yet, so try again. A second time changes nothing.
            if (now - card.since < SETTLE_MS) service.attachAccessibilityOverlayToWindow(window, card.surface)
        }
        // Only after the colour, because building a view takes longer.
        new.forEach { window -> cards.getValue(window).apply { touch = takeTouches(surface) } }
        val (kept, done) = (cards.keys - blocked).partition(keep)
        // Android does not tell when a window is gone for good, so the oldest go.
        (done + kept.dropLast(MAX)).forEach(::remove)
    }

    /** As large as the colour below it, because it is scaled with it. */
    private fun takeTouches(surface: SurfaceControl): SurfaceControlViewHost? = try {
        val display = service.getSystemService(DisplayManager::class.java).getDisplay(ScreenWindow.MAIN_DISPLAY)
        // Without some token Android refuses the touches. Nobody has to know it.
        SurfaceControlViewHost(service, display, Binder()).apply {
            setView(TouchView(service), SIDE, SIDE)
            val view = requireNotNull(surfacePackage)
            SurfaceControl.Transaction().setLayer(view.surfaceControl, 1).setVisibility(view.surfaceControl, true)
                .reparent(view.surfaceControl, surface).apply()
            view.release()
        }
    } catch (e: RuntimeException) {
        AppLogger.log("SERVICE", "Touches refused: ${e.javaClass.simpleName}")
        null
    }

    private class TouchView(service: AccessibilityService) : View(service) {
        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        /**
         * A trick, but with public calls only. [SurfaceControlViewHost.setView] has no parameter for this. It makes an
         * application window, and hands it to the view before it hands the same object to Android (so in 14, 16 and 17).
         * Android then lists the app below as if this was not there, and a tap does not take the focus from the app.
         */
        override fun setLayoutParams(params: ViewGroup.LayoutParams) {
            (params as WindowManager.LayoutParams).apply {
                type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            }
            super.setLayoutParams(params)
        }

        @Suppress("ClickableViewAccessibility") // Touches end here. There is nothing to press.
        override fun onTouchEvent(event: MotionEvent) = true
    }

    private fun surface() = colour?.let { colour ->
        SurfaceControl.Builder().setName("Blocked").build().also { surface ->
            SurfaceControl.Transaction().setBuffer(surface, colour).setScale(surface, SCALE, SCALE)
                .setLayer(surface, Int.MAX_VALUE).setVisibility(surface, true).apply()
        }
    }

    private fun remove(window: Int) {
        val card = cards.remove(window) ?: return
        SurfaceControl.Transaction().reparent(card.surface, null).apply()
        card.surface.release()
        card.touch?.release()
    }

    fun clear() = cards.keys.toList().forEach(::remove)

    companion object {
        /** How many windows outside the list keep their cover. */
        const val MAX = 8
        /**
         * Together 4096 pixels each way, more than any phone's or tablet's screen has. Android cuts it to the window, so
         * it also fits while the window opens, turns or changes its size.
         */
        private const val SIDE = 128
        private const val SCALE = 32f
        private const val SETTLE_MS = 1_000L
    }
}
