package com.andebugulin.nfcguard.service

import com.andebugulin.nfcguard.data.AppLogger
import com.andebugulin.nfcguard.receiver.ScheduleAlarmReceiver
import com.andebugulin.nfcguard.sync.StateSyncer

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.view.accessibility.AccessibilityEvent

/**
 * Tells [BlockerService] which app windows are open. Usage stats cannot do that: they miss
 * recents→app transitions on some phones and know nothing about split screen, pop-ups or
 * picture-in-picture.
 *
 * It reads which windows are open, whose they are and where, never their titles. In a browser it also reads the address
 * bar and checks which of the browser's own screens is showing, through [AddressBar] and only while a site could be blocked.
 */
class ForegroundDetectorService : AccessibilityService() {

    // The accessibility window token belongs to this service, never the background worker.
    private val splash = BlockSplash(this)
    private var enforcer: WindowEnforcer? = null
    private var browserInView = false
    private val main = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        AppLogger.init(this)
        enforcer = WindowEnforcer(
            this,
            requestCheck = { onWindowsChanged?.invoke() },
            watchContent = {
                browserInView = it
                listen()
            }
        ).also { it.stopNodeEvents() }
        instance = this
        mayReadWindows = serviceInfo?.run {
            capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_RETRIEVE_WINDOW_CONTENT != 0
        } != false
        isRunning = true
        listen()
        android.util.Log.d("FG_DETECTOR", "ForegroundDetectorService connected")
        AppLogger.log("SERVICE", "ForegroundDetectorService connected")

        // Issue #10: a force-stop puts the app in stopped state — pending
        // alarms are cancelled and implicit broadcasts are withheld, so
        // neither the 15-minute watchdog nor BootReceiver can bring blocking
        // back. An enabled AccessibilityService is the one component the
        // system rebinds on its own, which makes this the only dependable
        // recovery hook. Restore enforcement from persisted state.
        try {
            StateSyncer.restoreMonitoring(this)
            AppLogger.log("SERVICE", "Blocking restored on accessibility connect")
        } catch (e: Exception) {
            AppLogger.log("SERVICE", "Restore on accessibility connect failed: ${e.message}")
        }
    }

    /** Android only works out the window list while someone asks for it, so stop asking between sessions. */
    private fun listen() {
        serviceInfo = AccessibilityServiceInfo().apply {
            feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
            eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
            // No package filter. Every app switch matters.
            if (watching) {
                eventTypes = eventTypes or AccessibilityEvent.TYPE_WINDOWS_CHANGED
                flags = AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                notificationTimeout = 0
                if (browserInView) {
                    // The event a browser sends when its address changes. Every other app sends it too.
                    eventTypes = eventTypes or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                    flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                }
            } else {
                notificationTimeout = 100
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            enforcer?.contentChanged(event.windowId)
            return
        }
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            event.packageName?.let {
                enforcer?.observed(event.windowId, it.toString(), event.className?.toString(), event.eventTime)
            }
            healIfDue(SystemClock.elapsedRealtime())
        }
        onWindowsChanged?.invoke()
    }

    /**
     * HyperOS can kill nfcGuard and drop its alarms while leaving this
     * service bound, so [onServiceConnected] never runs again and a schedule
     * start silently waits for something else to wake the app. Every app
     * switch reaches us, which makes this the place to notice: start any
     * schedule whose start was missed, and if the blocker service is gone,
     * restore it (which also re-arms the alarms). Throttled so a busy user
     * costs one state read per [HEAL_INTERVAL_MS]. While the blocker runs, that
     * read waits: this thread has its cover to put up first.
     */
    private fun healIfDue(now: Long) {
        if (now - lastHealAt < HEAL_INTERVAL_MS) return
        lastHealAt = now
        if (BlockerService.isRunning()) main.postDelayed(heal, HEAL_DELAY_MS) else heal.run()
    }

    private val heal = Runnable {
        try {
            ScheduleAlarmReceiver.catchUpMissedTransitions(this)
            StateSyncer.restartIfMissing(this)
        } catch (e: Exception) {
            AppLogger.log("SERVICE", "Heal on app switch failed: ${e.message}")
        }
    }

    override fun onInterrupt() {
        splash.dismiss()
        android.util.Log.w("FG_DETECTOR", "ForegroundDetectorService interrupted")
    }

    private fun disconnect() {
        splash.dismiss()
        main.removeCallbacks(heal)
        if (instance === this) {
            instance = null
            isRunning = false
            enforcer?.close()
            onWindowsChanged?.invoke()
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        disconnect()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        disconnect()
        super.onDestroy()
        android.util.Log.d("FG_DETECTOR", "ForegroundDetectorService destroyed")
    }

    companion object {
        internal val blockSplash: BlockSplash? get() = instance?.splash

        private const val HEAL_INTERVAL_MS = 15_000L
        private const val HEAL_DELAY_MS = 1_000L

        @Volatile
        private var lastHealAt = -HEAL_INTERVAL_MS

        /** Set while [BlockerService] wants to hear about window changes. Called on the main thread. */
        @Volatile internal var onWindowsChanged: (() -> Unit)? = null

        /** What sees every window, or null while accessibility is off. Main thread only. */
        internal val windows: WindowEnforcer? get() = instance?.enforcer

        private var watching = false

        /** Main thread only. */
        internal fun watchWindows(watch: Boolean) {
            if (watching == watch) return
            watching = watch
            instance?.listen()
        }

        @Volatile
        var isRunning: Boolean = false
            private set

        /**
         * Android 8 to 10 bind the service with the rights it had before an update of the app. The first versions did
         * not ask for the window list, so after an update from one of them there is none until Android binds it anew.
         */
        @Volatile internal var mayReadWindows = true
            private set

        @Volatile
        private var instance: ForegroundDetectorService? = null

        /**
         * Use AccessibilityService's performGlobalAction to send user HOME.
         * More reliable than launching a HOME Intent from a background service,
         * especially on MIUI/HyperOS which blocks background activity starts.
         *
         * Returns true if the action was dispatched, false if service unavailable.
         */
        fun goHome(): Boolean {
            return try {
                instance?.performGlobalAction(GLOBAL_ACTION_HOME) ?: false
            } catch (e: Exception) {
                android.util.Log.e("FG_DETECTOR", "goHome failed: ${e.message}")
                false
            }
        }

        /**
         * Check if the accessibility service is enabled in system settings.
         */
        fun isEnabled(context: Context): Boolean {
            val serviceName = "${context.packageName}/${ForegroundDetectorService::class.java.canonicalName}"
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            val colonSplitter = TextUtils.SimpleStringSplitter(':')
            colonSplitter.setString(enabledServices)
            while (colonSplitter.hasNext()) {
                if (colonSplitter.next().equals(serviceName, ignoreCase = true)) {
                    return true
                }
            }
            return false
        }
    }
}
