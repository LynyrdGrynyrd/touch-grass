package com.andebugulin.nfcguard.service

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.hardware.HardwareBuffer
import android.os.Build
import android.os.SystemClock
import android.view.SurfaceControl
import androidx.annotation.MainThread
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.toArgb
import com.andebugulin.nfcguard.ui.GrassPalette

/**
 * A plain cover inside the blocked app's own window, for its live card in Recents and for when another app's see-through
 * window lies above it. Android draws it wherever it draws that window, also where the window list does not have the app.
 * So it can't lie over anything else. It takes no touches.
 */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
@MainThread
internal class CardCovers(private val service: AccessibilityService) {
    private class Card(val surface: SurfaceControl, var since: Long)

    private val cards = LinkedHashMap<Int, Card>()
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
        for (window in blocked) {
            val card = cards[window]?.also { if (isNew(window)) it.since = now } ?: Card(surface() ?: return, now).also { cards[window] = it }
            // Android 14 does not tell when the window has no surface yet, so try again. A second time changes nothing.
            if (now - card.since < SETTLE_MS) service.attachAccessibilityOverlayToWindow(window, card.surface)
        }
        val (kept, done) = (cards.keys - blocked).partition(keep)
        // Android does not tell when a window is gone for good, so the oldest go.
        (done + kept.dropLast(MAX)).forEach(::remove)
    }

    private fun surface() = colour?.let { colour ->
        SurfaceControl.Builder().setName("Blocked").build().also { surface ->
            SurfaceControl.Transaction().setBuffer(surface, colour).setScale(surface, SCALE, SCALE)
                .setLayer(surface, Int.MAX_VALUE).setVisibility(surface, true).apply()
        }
    }

    private fun remove(window: Int) {
        val card = cards.remove(window) ?: return
        // A busy app can still hang it into its window later. Nothing would take it away again, so it must be out of sight.
        SurfaceControl.Transaction().setVisibility(card.surface, false).reparent(card.surface, null).apply()
        card.surface.release()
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
