package com.andebugulin.nfcguard.service

import android.app.AppOpsManager
import android.app.usage.UsageEvents.Event.ACTIVITY_PAUSED
import android.app.usage.UsageEvents.Event.ACTIVITY_RESUMED
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.shadows.ShadowUsageStatsManager.EventBuilder
import java.time.Duration

/** Which apps are in front, from usage events alone. One detector lives through each test, as it does in the service. */
@RunWith(RobolectricTestRunner::class)
class ForegroundAppDetectorTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val usm: UsageStatsManager
        get() = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
    private val detector by lazy { ForegroundAppDetector(context) }
    private val now get() = System.currentTimeMillis()

    private fun addEvent(app: String, at: Long, type: Int, activity: String = "Main") {
        shadowOf(usm).addEvent(EventBuilder.buildEvent().setPackage(app).setClass(activity)
            .setTimeStamp(at).setEventType(type).build())
    }

    @Test fun `returns the most recently resumed app first`() {
        addEvent("com.old", now - 20_000, ACTIVITY_RESUMED)
        addEvent("com.current", now - 1_000, ACTIVITY_RESUMED)

        assertEquals("both halves of a split screen are resumed", listOf("com.current", "com.old"), detector.visible())
    }

    @Test fun `an app resumed after being paused is still foreground`() {
        // Chrome paused by our own overlay reproduces it.
        addEvent("com.chrome", now - 5_000, ACTIVITY_RESUMED)
        addEvent("com.chrome", now - 4_000, ACTIVITY_PAUSED)
        addEvent("com.chrome", now - 1_000, ACTIVITY_RESUMED)

        assertEquals(listOf("com.chrome"), detector.visible())
    }

    @Test fun `an app paused after its last resume is not foreground`() {
        addEvent("com.gone", now - 5_000, ACTIVITY_RESUMED)
        addEvent("com.gone", now - 1_000, ACTIVITY_PAUSED)

        assertEquals(emptyList<String>(), detector.visible())
    }

    @Test fun `moving between screens of one app keeps it in front`() {
        addEvent("com.app", now - 5_000, ACTIVITY_RESUMED, "List")
        addEvent("com.app", now - 1_000, ACTIVITY_PAUSED, "List")
        addEvent("com.app", now - 900, ACTIVITY_RESUMED, "Detail")

        assertEquals(listOf("com.app"), detector.visible())
    }

    @Test fun `later calls pick up only what is new and keep what they knew`() {
        addEvent("com.first", now - 30 * 60_000, ACTIVITY_RESUMED)
        assertEquals("open since long before focus started", listOf("com.first"), detector.visible())
        assertTrue("so HOME has nothing to wait for", detector.quietFor() > 60_000)
        assertEquals(listOf("com.first"), detector.visible())

        addEvent("com.first", now - 300, ACTIVITY_PAUSED)
        addEvent("com.second", now - 200, ACTIVITY_RESUMED)
        repeat(3) { assertEquals(listOf("com.second"), detector.visible()) }
    }

    /** On the Android 8 emulator its clock was 1.5 seconds ahead, so a blocked app stayed open for that much longer. */
    @Test fun `an event is read at once, whatever Android's own clock says`() {
        // Two seconds either way, and the last one could only be read a moment after it happened.
        for (stamped in listOf(1_900L, 0L, -2_300L)) {
            val app = "com.app$stamped"
            assertEquals(emptyList<String>(), detector.inFront())
            addEvent(app, now + stamped, ACTIVITY_RESUMED)
            assertEquals(listOf(app), detector.inFront())
            assertTrue(app, detector.quietFor() >= 0)
            addEvent(app, now + stamped, ACTIVITY_PAUSED)
        }
    }

    /** Android moves the events it has recorded along before it answers. */
    @Test fun `setting the clock back makes no old event new`() {
        addEvent("com.left", now - 20 * 60_000, ACTIVITY_RESUMED)
        addEvent("com.left", now - 10 * 60_000, ACTIVITY_PAUSED)
        addEvent("com.app", now - 10 * 60_000, ACTIVITY_RESUMED)
        assertEquals(listOf("com.app"), detector.inFront())
        // Here only the clock that nobody can set moves on. So the other one is half an hour back.
        ShadowSystemClock.advanceBy(Duration.ofMinutes(30))
        shadowOf(usm).simulateTimeChange(-30 * 60_000L)
        assertEquals(listOf("com.app"), detector.inFront())
        assertTrue("HOME has nothing to wait for", detector.quietFor() >= 40 * 60_000)

        addEvent("com.app", now + 1_500, ACTIVITY_PAUSED)
        addEvent("com.new", now + 1_500, ACTIVITY_RESUMED)
        assertEquals(listOf("com.new"), detector.inFront())
        assertTrue("this one has to", detector.quietFor() < 1_000)
    }

    @Test fun `the home screen coming back ends an app that crashed without pausing`() {
        addEvent("com.crashed", now - 5_000, ACTIVITY_RESUMED)
        addEvent("com.home", now - 1_000, ACTIVITY_RESUMED)

        assertEquals(listOf("com.home"), detector.visible(launchers = setOf("com.home")))
    }

    @Test fun `losing usage access forgets what was open`() {
        addEvent("com.app", now - 1_000, ACTIVITY_RESUMED)
        assertEquals(listOf("com.app"), detector.visible())
        shadowOf(context.getSystemService(AppOpsManager::class.java)).setMode(
            AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName, AppOpsManager.MODE_IGNORED
        )
        assertEquals(emptyList<String>(), detector.visible())
    }

    @Test fun `with nothing resumed the most recently used app is the best guess`() {
        fun used(app: String, at: Long) = shadowOf(usm).addUsageStats(UsageStatsManager.INTERVAL_DAILY,
            org.robolectric.shadows.ShadowUsageStatsManager.UsageStatsBuilder.newBuilder()
                .setPackageName(app).setFirstTimeStamp(now - 60_000).setLastTimeStamp(now).setLastTimeUsed(at).build())
        used("com.earlier", now - 50_000)
        used("com.latest", now - 10_000)
        assertEquals(listOf("com.latest"), detector.visible())
    }

    @Test fun `an app that is only the most recently used is not in front`() {
        shadowOf(usm).addUsageStats(UsageStatsManager.INTERVAL_DAILY,
            org.robolectric.shadows.ShadowUsageStatsManager.UsageStatsBuilder.newBuilder()
                .setPackageName("com.left").setFirstTimeStamp(now - 60_000).setLastTimeStamp(now).setLastTimeUsed(now - 500).build())
        assertEquals(emptyList<String>(), detector.inFront())
        addEvent("com.app", now - 400, ACTIVITY_RESUMED)
        assertEquals(listOf("com.app"), detector.inFront())
        addEvent("com.app", now - 300, ACTIVITY_PAUSED)
        assertEquals(emptyList<String>(), detector.inFront())
    }

    @Test fun `reports nothing when no source has data`() {
        assertEquals(emptyList<String>(), detector.visible())
    }
}
