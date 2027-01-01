package com.andebugulin.nfcguard.service

import com.andebugulin.nfcguard.data.AppLogger

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock

/**
 * Request HOME. Android may leave the app running and visible in Recents.
 *
 * Preferred over [OverlayEnforcer] when [ForegroundDetectorService] is
 * running, because (a) we can ask the accessibility service to dispatch
 * HOME (bypasses MIUI's background-activity-start restriction) and
 * (b) the SYSTEM_ALERT_WINDOW overlay races badly with accessibility's
 * own window-state events on Samsung and some MIUI builds.
 *
 * HOME takes a few hundred milliseconds to work, and then closes whatever is
 * in front. Nothing takes it back. So for the same app it is repeated only
 * with proof that the first one did not work, see [mayRepeat].
 *
 * Can be used from any thread.
 */
class ForceCloseEnforcer(private val context: Context) : Enforcer {

    private var app: String? = null
    private var sentAt = 0L
    private var accepted = false
    private var overtaken = false

    /** How often HOME was asked to remove the app that is in view now. */
    @get:Synchronized internal var tries = 0
        private set

    internal enum class HomeResult { SENT, ALREADY_SENT, FAILED }

    override suspend fun block(packageName: String): Boolean =
        sendHome(packageName, stillInFront = false) != HomeResult.FAILED

    /** @param stillInFront see [mayRepeat]. Counts only if HOME was sent for this app before. */
    @Synchronized internal fun sendHome(packageName: String, stillInFront: Boolean): HomeResult {
        if (packageName != app) forget()
        if (settling() > 0 || tries > 0 && !mayRepeat(stillInFront)) {
            return if (accepted) HomeResult.ALREADY_SENT else HomeResult.FAILED
        }
        app = packageName
        sentAt = SystemClock.elapsedRealtime()
        tries++
        accepted = forceClose(packageName)
        return if (accepted) HomeResult.SENT else HomeResult.FAILED
    }

    /**
     * The window list can show an app half a second after it has left, so it is no proof.
     *
     * @param stillInFront usage events, read after [SETTLE_MS], say that the app is the last one in front.
     */
    @Synchronized internal fun mayRepeat(stillInFront: Boolean) = !accepted || stillInFront && !overtaken &&
        context.getSystemService(AudioManager::class.java).mode == AudioManager.MODE_NORMAL

    /** A window of this app has reported itself, or a call starts. Another HOME could close it. */
    @Synchronized internal fun overtakenBy(other: String?) {
        if (tries > 0 && other != app) overtaken = true
    }

    @Synchronized internal fun sentFor(packageName: String) = tries > 0 && packageName == app

    /** Milliseconds until HOME had its time to work, or 0 when it can be sent again. */
    @Synchronized internal fun settling(): Long =
        if (tries == 0) 0L else (SETTLE_MS - (SystemClock.elapsedRealtime() - sentAt)).coerceAtLeast(0L)

    override suspend fun onAllowed() = forget()

    /** The app has left the screen. Opening it again is met with HOME at once. */
    @Synchronized internal fun forget() {
        app = null
        tries = 0
        overtaken = false
    }

    override fun onDestroy() {
        // Nothing to release
    }

    private fun forceClose(packageName: String): Boolean {
        AppLogger.log("SERVICE", "Requesting Home for a blocked app")

        // 1. HOME. Prefer the AccessibilityService (works around MIUI's
        //    BAL restrictions); fall back to a HOME intent.
        var sentHome = false
        if (ForegroundDetectorService.isRunning) {
            sentHome = ForegroundDetectorService.goHome()
            if (sentHome) android.util.Log.d(TAG, "Sent HOME via AccessibilityService")
        }
        if (!sentHome) {
            try {
                val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME)
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                context.startActivity(homeIntent)
                android.util.Log.d(TAG, "Sent HOME via Intent fallback")
            } catch (e: Exception) {
                android.util.Log.e(TAG, "Failed to launch home: ${e.message}")
                return false
            }
        }

        // As of Android 14, ActivityManager can only stop our own processes.
        // Older versions allow a best-effort request. It cannot confirm that the app exited.
        if (Build.VERSION.SDK_INT < 34) {
            try {
                context.getSystemService(ActivityManager::class.java).killBackgroundProcesses(packageName)
            } catch (_: RuntimeException) {
                android.util.Log.w(TAG, "Background stop request denied")
            }
        }

        return true
    }

    private companion object {
        const val TAG = "FORCE_CLOSE_ENFORCER"
        /** By now the window list and usage events know whether the app has left. They can be 500 ms behind. */
        const val SETTLE_MS = 1_000L
    }
}
