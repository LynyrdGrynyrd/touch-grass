package com.andebugulin.nfcguard.service

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.view.Gravity
import android.view.WindowManager
import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.data.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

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
 * can't try to addView/removeView the same View. Window updates run on
 * the main dispatcher inside [NonCancellable] so a coroutine cancel
 * mid-flip doesn't leave the view in a half-attached state.
 *
 * The overlay's own touch listener calls [onTouch] so the service can
 * re-check the foreground app (the user may have already navigated
 * away, in which case the overlay should hide itself).
 */
class OverlayEnforcer(
    private val context: Context,
    private val canShow: () -> Boolean = { true },
    private val onTouch: () -> Unit
) : Enforcer {

    private val windowManager: WindowManager =
        context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private val mutex = Mutex()
    @Volatile private var view: BlockerPanel? = null
    @Volatile private var displayed: Request? = null

    // The same blocked package is observed several times a second. Only recalculate
    // its explanation when the inputs or the minute on the clock change.
    private data class Request(
        val packageName: String,
        val state: AppState,
        val enforcement: BlockerService.Enforcement,
        val minute: Long = System.currentTimeMillis() / 60_000
    )
    @Volatile private var isShowing = false

    override suspend fun block(packageName: String): Boolean = showSafe(null)

    internal suspend fun block(packageName: String, state: AppState, enforcement: BlockerService.Enforcement): Boolean =
        showSafe(Request(packageName, state, enforcement))

    override suspend fun onAllowed() {
        // Always attempt to hide — overlay may be lingering from a tick
        // when accessibility was off and we used the overlay path.
        hideSafe()
    }

    override fun onDestroy() {
        displayed = null
        // Force cleanup on destroy. Runs on the main thread already
        // (Service.onDestroy contract). Do NOT take the mutex here —
        // hideSafe() may be holding it while waiting to detach
        // the view on this same main thread → deadlock.
        try {
            view?.let { v ->
                windowManager.removeViewImmediate(v)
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
        displayed = null
        try {
            view?.let { v ->
                windowManager.removeViewImmediate(v)
                view = null
                isShowing = false
                android.util.Log.d(TAG, "Force-removed stale overlay")
                AppLogger.log("SERVICE", "Force-removed stale overlay (0 active modes)")
            }
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Error force-removing overlay: ${e.message}")
            view = null
            isShowing = false
        }
    }

    private suspend fun showSafe(request: Request?): Boolean = mutex.withLock {
        if (isShowing && (view == null || displayed == request)) return@withLock view != null && canShow()
        withContext(Dispatchers.Main + NonCancellable) {
            // A queued check can reach Main after the screen locked or focus ended.
            if (!canShow()) return@withContext false
            if (view == null) isShowing = show()
            val panel = view ?: return@withContext false
            // Updating a deadline or the explanation for the same app never replays the lock.
            val changedApp = displayed != null && displayed?.packageName != request?.packageName
            displayed = request
            val reason = request?.let {
                blockReason(it.state, it.packageName, enforcement = it.enforcement)
            }
            panel.showReason(reason, newBlock = changedApp)
            isShowing && canShow()
        }
    }

    private suspend fun hideSafe() = mutex.withLock {
        if (view == null) return@withLock
        withContext(Dispatchers.Main + NonCancellable) {
            if (view != null) forceHideImmediate()
        }
    }

    /** The blocker obeys the user's screen timeout and stays behind the keyguard. */
    @Suppress("DEPRECATION")
    internal fun windowParams() = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_FULLSCREEN or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.OPAQUE
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    private fun show(): Boolean {
        android.util.Log.d(TAG, "SHOWING OVERLAY")
        return try {
            // Cover the app immediately. Never fade in over its contents.
            val panel = BlockerPanel(context, onTouch).apply { addOnAttachStateChangeListener(CoversUp) }
            windowManager.addView(panel, windowParams())
            view = panel

            AppLogger.log("SERVICE", "OVERLAY SHOWN successfully")
            true
        } catch (e: Exception) {
            AppLogger.log("SERVICE", "OVERLAY FAILED: ${e.javaClass.simpleName} - ${e.message}")
            android.util.Log.e(TAG, "FAILED TO SHOW OVERLAY", e)
            view = null
            false
        }
    }

    private companion object {
        const val TAG = "OVERLAY_ENFORCER"
    }
}
