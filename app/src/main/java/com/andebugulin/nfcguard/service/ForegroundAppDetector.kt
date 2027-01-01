package com.andebugulin.nfcguard.service

import com.andebugulin.nfcguard.data.Permissions

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.SystemClock
import kotlin.math.abs

/**
 * Resolves the apps in the foreground from usage events. This is how a phone without the
 * accessibility service is watched. With it, [WindowEnforcer] sees the windows themselves.
 *
 * Every activity that has resumed and not paused since is in front. From Android 10 that can be
 * several at once: both halves of a split screen, or a pop-up and the app below it. Events are read
 * once, then only what was added since the last call.
 *
 * When no activity is resumed it falls back to `queryUsageStats`, the most recently used package
 * across the last 5 minutes.
 *
 * Not thread safe. Only the monitor's worker calls it.
 */
class ForegroundAppDetector(private val context: Context) {

    private val usageStatsManager =
        context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager

    private class Resumed(val app: String, val at: Long)

    /** By app and activity name. */
    private val resumed = LinkedHashMap<String, Resumed>()
    private var readUntil = 0L
    private var newestEvent = 0L
    private var changedAt = 0L
    private var clockOffset = 0L
    private var mostRecent: String? = null

    /** Apps in the foreground, the latest first. Empty when nothing could be found out. */
    fun visible(launchers: Set<String> = emptySet()): List<String> {
        val inFront = inFront(launchers) ?: return emptyList()
        return inFront.ifEmpty {
            listOfNotNull(mostRecent ?: resolveFromUsageStatsFallback().also { mostRecent = it })
        }
    }

    /** Like [visible] without the guess. Empty while one app makes way for another, null without usage access. */
    fun inFront(launchers: Set<String> = emptySet()): List<String>? {
        // Without access there are no more events, so what we know would never change again.
        if (!Permissions.hasUsageStats(context)) {
            readUntil = 0L
            return null
        }
        readNewEvents(launchers)
        return resumed.values.sortedByDescending { it.at }.map { it.app }.distinct()
    }

    /** For how long no app has come or gone, as of the last look at the events. */
    fun quietFor(): Long = System.currentTimeMillis() - changedAt

    private fun readNewEvents(launchers: Set<String>) {
        val now = System.currentTimeMillis()
        val offset = now - SystemClock.elapsedRealtime()
        // Android moves its recorded events along when the clock changes. Start over.
        val startOver = readUntil == 0L || abs(offset - clockOffset) > CLOCK_STEP_MS
        clockOffset = offset
        if (startOver) {
            resumed.clear()
            newestEvent = 0L
            mostRecent = null
        }
        try {
            // Android stamps events with a clock of its own, which it only corrects once it is off by more than this.
            val events = usageStatsManager.queryEvents(
                if (startOver) now - FIRST_READ_MS else readUntil - CLOCK_STEP_MS - OVERLAP_MS, now + CLOCK_STEP_MS
            )
            val event = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                val app = event.packageName
                val activity = "$app/${event.className}"
                when (event.eventType) {
                    UsageEvents.Event.ACTIVITY_RESUMED -> {
                        // An app that crashes never pauses. The home screen coming back shows it has gone.
                        if (app in launchers) resumed.clear()
                        resumed[activity] = Resumed(app, event.timeStamp)
                    }
                    UsageEvents.Event.ACTIVITY_PAUSED -> resumed.remove(activity)
                    UsageEvents.Event.DEVICE_STARTUP -> resumed.clear()
                    else -> continue
                }
                if (event.timeStamp > newestEvent) {
                    newestEvent = event.timeStamp
                    changedAt = minOf(now, event.timeStamp)
                    mostRecent = null
                }
            }
            readUntil = now
        } catch (e: Exception) {
            android.util.Log.e(TAG, "queryEvents failed: ${e.message}")
        }
    }

    private fun resolveFromUsageStatsFallback(): String? {
        val now = System.currentTimeMillis()
        val stats = usageStatsManager.queryUsageStats(
            UsageStatsManager.INTERVAL_DAILY,
            now - USAGE_STATS_LOOKBACK_MS,
            now
        )
        return stats?.maxByOrNull { it.lastTimeUsed }?.packageName
    }

    private companion object {
        const val TAG = "FG_DETECTOR"
        const val FIRST_READ_MS = 60L * 60 * 1000
        /** Events are stamped a moment before they can be read. Reading one twice changes nothing. */
        const val OVERLAP_MS = 1_000L
        const val CLOCK_STEP_MS = 2_000L
        const val USAGE_STATS_LOOKBACK_MS = 5L * 60 * 1000
    }
}
