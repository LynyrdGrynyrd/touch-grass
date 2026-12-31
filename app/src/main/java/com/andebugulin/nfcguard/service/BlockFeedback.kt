package com.andebugulin.nfcguard.service

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.widget.Toast
import androidx.annotation.MainThread
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.ui.noticeDurationMillis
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
            val valid = stillValid()
            val window = host()
            // Keep a card that is up. Building it again takes the main thread just when the next cover needs it.
            if (!valid || window == null || window !== splash) hide.run()
            if (!valid) return@post
            active = true
            splash = window?.takeIf { it.show(gentle) }
            if (splash == null) {
                // A disconnect or an OEM window refusal must not interrupt enforcement.
                runCatching {
                    val title = context.getString(if (gentle) R.string.splash_paused else R.string.splash_blocked)
                    val hint = context.getString(if (gentle) R.string.splash_visit else R.string.splash_review)
                    toast = Toast.makeText(context, "$title. $hint", Toast.LENGTH_LONG).also { it.show() }
                }
            }
            val timeout = context.noticeDurationMillis(DURATION_MS, actionable = false)
            if (splash != null) main.postDelayed(fade, timeout - FADE_MS)
            main.postDelayed(hide, timeout)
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
        card?.let {
            if (it.gentle == gentle) {
                it.renew()
                return true
            }
        }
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
