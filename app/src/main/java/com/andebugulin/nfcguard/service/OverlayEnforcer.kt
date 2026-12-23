package com.andebugulin.nfcguard.service

import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.data.AppLogger
import com.andebugulin.nfcguard.ui.MainActivity

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import androidx.compose.ui.graphics.toArgb
import com.andebugulin.nfcguard.ui.GrassPalette
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Block a foreground app by drawing a full-screen `BLOCKED` view via
 * `SYSTEM_ALERT_WINDOW`.
 *
 * Used when [ForegroundDetectorService] is NOT running (accessibility
 * permission off). Force-close is preferred when accessibility is on,
 * because the overlay's own window event races badly with
 * accessibility on Samsung and some MIUI builds.
 *
 * Thread safety: show/hide are mutex-guarded so two concurrent ticks
 * can't try to addView/removeView the same View. The animation runs on
 * the main dispatcher inside [NonCancellable] so a coroutine cancel
 * mid-flip doesn't leave the view in a half-attached state.
 *
 * The overlay's own touch listener calls [onTouch] so the service can
 * re-check the foreground app (the user may have already navigated
 * away, in which case the overlay should hide itself).
 */
class OverlayEnforcer(
    private val context: Context,
    private val onTouch: () -> Unit
) : Enforcer {

    private val windowManager: WindowManager =
        context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private val mutex = Mutex()
    @Volatile private var view: View? = null
    private var isShowing = false
    private var animating = false

    override suspend fun block(packageName: String) {
        showSafe()
    }

    override suspend fun onAllowed(currentApp: String, isLauncher: Boolean) {
        // Always attempt to hide — overlay may be lingering from a tick
        // when accessibility was off and we used the overlay path.
        hideSafe()
    }

    override fun onDestroy() {
        // Force cleanup on destroy. Runs on the main thread already
        // (Service.onDestroy contract). Do NOT take the mutex here —
        // hideSafe() may be holding it while waiting for an animation
        // callback on this same main thread → deadlock.
        try {
            view?.let { v ->
                windowManager.removeView(v)
                view = null
                isShowing = false
                android.util.Log.d(TAG, "Overlay force-removed in onDestroy")
            }
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Error cleaning up overlay in onDestroy: ${e.message}")
            view = null
            isShowing = false
        }
    }

    /**
     * Force-remove without animation. The service calls this on a mode
     * transition that arrived with empty activeModeIds to short-circuit
     * the race where the prior monitoring loop is about to show an
     * overlay with stale data.
     */
    fun forceHideImmediate() {
        try {
            view?.let { v ->
                v.animate()?.cancel()
                windowManager.removeView(v)
                view = null
                isShowing = false
                animating = false
                android.util.Log.d(TAG, "Force-removed stale overlay")
                AppLogger.log("SERVICE", "Force-removed stale overlay (0 active modes)")
            }
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Error force-removing overlay: ${e.message}")
            view = null
            isShowing = false
            animating = false
        }
    }

    private suspend fun showSafe() {
        mutex.withLock {
            if (isShowing || animating) {
                android.util.Log.w(TAG, "Overlay already showing or animating, skipping")
                return
            }
            animating = true
            withContext(Dispatchers.Main + NonCancellable) {
                try {
                    if (view != null) {
                        android.util.Log.w(TAG, "Overlay view exists, cleaning up first")
                        try { windowManager.removeView(view) } catch (e: Exception) {
                            android.util.Log.e(TAG, "Error removing old overlay: ${e.message}")
                        }
                        view = null
                    }
                    isShowing = show()
                } finally {
                    animating = false
                }
            }
        }
    }

    private suspend fun hideSafe() = mutex.withLock {
        if (view == null) return@withLock
        // Hiding is immediate. A canceled animation must never hold the service mutex.
        withContext(Dispatchers.Main + NonCancellable) {
            if (view != null) forceHideImmediate()
        }
    }

    private fun show(): Boolean {
        android.util.Log.d(TAG, "SHOWING OVERLAY")
        return try {
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                else
                    @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    @Suppress("DEPRECATION") WindowManager.LayoutParams.FLAG_FULLSCREEN or
                    @Suppress("DEPRECATION") WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.OPAQUE
            )
            params.gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                params.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }

            view = createBlockerView()
            view?.apply { alpha = 0f; scaleX = 0.95f; scaleY = 0.95f }
            windowManager.addView(view, params)
            view?.animate()
                ?.alpha(1f)?.scaleX(1f)?.scaleY(1f)
                ?.setDuration(400)
                ?.setInterpolator(DecelerateInterpolator(1.5f))
                ?.start()

            AppLogger.log("SERVICE", "OVERLAY SHOWN successfully")
            true
        } catch (e: Exception) {
            AppLogger.log("SERVICE", "OVERLAY FAILED: ${e.javaClass.simpleName} - ${e.message}")
            android.util.Log.e(TAG, "FAILED TO SHOW OVERLAY", e)
            view = null
            false
        }
    }

    private fun createBlockerView(): View {
        return object : FrameLayout(context) {
            override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
                if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) onTouch()
                return super.dispatchTouchEvent(event)
            }
        }.apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(GrassPalette.Night.toArgb())
            isClickable = true
            isFocusable = true

            @Suppress("DEPRECATION")
            systemUiVisibility = (View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)

            // The action opens the NFC-listening Activity; the overlay itself
            // does not consume tag scans or change the enforcement state.
            val scroller = ScrollView(context).apply {
                isFillViewport = true
                setPadding(dp(24), dp(24), dp(24), dp(24))
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
                setOnApplyWindowInsetsListener { v, insets ->
                    @Suppress("DEPRECATION")
                    var top = insets.systemWindowInsetTop
                    @Suppress("DEPRECATION")
                    var bottom = insets.systemWindowInsetBottom
                    if (Build.VERSION.SDK_INT >= 28) {
                        insets.displayCutout?.let { cutout ->
                            top = maxOf(top, cutout.safeInsetTop)
                            bottom = maxOf(bottom, cutout.safeInsetBottom)
                        }
                    }
                    v.setPadding(dp(24), dp(24) + top, dp(24), dp(24) + bottom)
                    insets
                }
            }
            val centering = FrameLayout(context).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = FrameLayout.LayoutParams(
                    minOf(dp(420), (context.resources.displayMetrics.widthPixels - dp(48)).coerceAtLeast(dp(1))),
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
                )
                background = rounded(GrassPalette.Panel.toArgb(), 28)
                setPadding(dp(22), dp(26), dp(22), dp(26))
                addView(ImageView(context).apply {
                    setImageResource(R.drawable.ic_launcher_foreground)
                    background = rounded(GrassPalette.Moss.toArgb(), 44)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    layoutParams = LinearLayout.LayoutParams(dp(88), dp(88))
                })
                addView(label(R.string.tg_block_eyebrow, 12f, GrassPalette.Lime.toArgb(), 14, true))
                addView(label(R.string.tg_block_title, 32f, GrassPalette.Cream.toArgb(), 10, true))
                addView(label(R.string.tg_block_instructions, 16f, GrassPalette.Fog.toArgb(), 10))
                addView(Button(context).apply {
                    text = context.getString(R.string.tg_block_open)
                    textSize = 16f
                    setTextColor(GrassPalette.Night.toArgb())
                    background = RippleDrawable(
                        ColorStateList.valueOf(0x240D1712),
                        rounded(GrassPalette.Lime.toArgb(), 16),
                        null
                    )
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    isAllCaps = false
                    minHeight = dp(52)
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(20) }
                    setOnClickListener {
                        val intent = Intent(context, MainActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                        }
                        context.startActivity(intent)
                    }
                })
            }
            centering.addView(card)
            scroller.addView(centering)
            addView(scroller)
        }
    }

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).roundToInt()

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun label(id: Int, size: Float, color: Int, margin: Int, bold: Boolean = false) =
        TextView(context).apply {
            setText(id)
            textSize = size
            gravity = Gravity.CENTER
            setTextColor(color)
            if (bold) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(margin) }
        }

    private companion object {
        const val TAG = "OVERLAY_ENFORCER"
    }
}
