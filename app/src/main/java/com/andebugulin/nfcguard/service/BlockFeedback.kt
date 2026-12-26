package com.andebugulin.nfcguard.service

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import android.widget.Toast
import androidx.annotation.MainThread
import com.andebugulin.nfcguard.R
import kotlin.math.roundToInt

/** One temporary confirmation per accepted HOME, independent of the blocking window. */
internal class BlockFeedback(
    private val context: Context,
    private val host: () -> BlockSplash? = { ForegroundDetectorService.blockSplash }
) {
    private val main = Handler(Looper.getMainLooper())
    private var splash: BlockSplash? = null
    private var toast: Toast? = null
    @Volatile private var active = false
    private val fade = Runnable { splash?.fadeOut(FADE_MS) }
    private val hide = Runnable {
        splash?.dismiss()
        splash = null
        toast?.cancel()
        toast = null
        active = false
    }

    fun show(gentle: Boolean, stillValid: () -> Boolean) {
        active = true
        main.post {
            main.removeCallbacks(fade)
            main.removeCallbacks(hide)
            hide.run()
            if (!stillValid()) return@post
            active = true
            val window = host()
            if (window != null && window.show(gentle)) {
                splash = window
            } else {
                // A disconnect or an OEM window refusal must not interrupt enforcement.
                runCatching {
                    val title = context.getString(if (gentle) R.string.splash_paused else R.string.splash_blocked)
                    val hint = context.getString(if (gentle) R.string.splash_visit else R.string.splash_review)
                    toast = Toast.makeText(context, "$title. $hint", Toast.LENGTH_LONG).also { it.show() }
                }
            }
            val timeout = if (Build.VERSION.SDK_INT >= 29) {
                context.getSystemService(AccessibilityManager::class.java)
                    .getRecommendedTimeoutMillis(DURATION_MS, AccessibilityManager.FLAG_CONTENT_TEXT)
            } else DURATION_MS
            if (splash != null) main.postDelayed(fade, timeout - FADE_MS)
            main.postDelayed(hide, timeout.toLong())
        }
    }

    /** Cancel even a queued card if the screen locks, the rule changes or the user leaves Home. */
    fun clear() {
        if (!active) return
        main.removeCallbacksAndMessages(null)
        if (Looper.myLooper() == main.looper) hide.run() else main.post(hide)
    }

    private companion object {
        const val DURATION_MS = 2_800
        const val FADE_MS = 180L
    }
}

/** Only the bound accessibility service has the token for this type of window. */
@MainThread
internal class BlockSplash(
    private val context: Context,
    private val windows: () -> WindowManager = { context.getSystemService(WindowManager::class.java) }
) {
    private var card: BlockSplashCard? = null

    fun show(gentle: Boolean): Boolean {
        dismiss()
        return try {
            val margin = (16 * context.resources.displayMetrics.density).roundToInt()
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = margin
            }
            val view = BlockSplashCard(context, gentle)
            windows().addView(view, params)
            card = view
            true
        } catch (_: RuntimeException) {
            false
        }
    }

    fun fadeOut(duration: Long) {
        card?.fadeOut(duration)
    }

    fun dismiss() {
        val view = card ?: return
        card = null
        view.animate().cancel()
        view.visibility = android.view.View.GONE
        // Android may have already detached the window when accessibility disconnects.
        runCatching { windows().removeViewImmediate(view) }
    }
}
