package com.andebugulin.nfcguard.service

import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.data.AppStateRepository
import com.andebugulin.nfcguard.testing.connectAccessibilityService
import com.andebugulin.nfcguard.testing.grantOverlayPermission
import com.andebugulin.nfcguard.testing.mode
import com.andebugulin.nfcguard.testing.resetAppStateRepository
import com.andebugulin.nfcguard.testing.setDetectorState
import com.andebugulin.nfcguard.testing.windowEvent

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Application
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers

/**
 * Regression tests for issue #10 (force-stop bypass on OneUI).
 *
 * A force-stop puts the app in stopped state: pending alarms are cancelled
 * and implicit broadcasts are withheld, so neither the 15-minute watchdog nor
 * `BootReceiver` can revive blocking. An enabled AccessibilityService is the
 * one component Android rebinds by itself, which makes `onServiceConnected`
 * the only dependable recovery hook — it must restore enforcement.
 */
@RunWith(RobolectricTestRunner::class)
class ForegroundDetectorServiceTest {

    private val app: Application get() = ApplicationProvider.getApplicationContext()

    @Before fun setUp() {
        resetAppStateRepository()
        grantOverlayPermission()
        shadowOf(app).clearStartedServices()
    }

    @After fun tearDown() {
        ForegroundDetectorService.onWindowsChanged = null
        ForegroundDetectorService.watchWindows(false)
    }

    private fun lastStartedService(): android.content.Intent? {
        var last: android.content.Intent? = null
        while (true) last = shadowOf(app).nextStartedService ?: break
        return last
    }

    /** Robolectric has no system side to ask for the current info. This is what the service sent. */
    private fun ForegroundDetectorService.requestedInfo(): AccessibilityServiceInfo =
        ReflectionHelpers.getField(this, "mInfo")

    @Test fun `every window event asks for a check at once`() {
        val service = connectAccessibilityService()
        var checks = 0
        ForegroundDetectorService.onWindowsChanged = { checks++ }
        service.get().onAccessibilityEvent(windowEvent(1, "example.home"))
        service.get().onAccessibilityEvent(AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOWS_CHANGED))
        assertEquals(2, checks)
        service.destroy()
        assertEquals("losing the service needs another way of looking", 3, checks)
    }

    @Test fun `the window list is requested only while something is blocked`() {
        val service = connectAccessibilityService()
        fun listsWindows() = service.get().requestedInfo().run {
            val both = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOWS_CHANGED
            val asked = flags and AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS != 0
            assertEquals(if (asked) both else AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, eventTypes)
            assertEquals(if (asked) 0L else 100L, notificationTimeout)
            asked
        }
        assertFalse(listsWindows())
        ForegroundDetectorService.watchWindows(true)
        assertTrue(listsWindows())
        ForegroundDetectorService.watchWindows(false)
        assertFalse(listsWindows())
        service.destroy()

        // Focus can start before Android connects the service.
        ForegroundDetectorService.watchWindows(true)
        val late = connectAccessibilityService()
        assertTrue(late.get().requestedInfo().flags and AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS != 0)
        late.destroy()
    }

    @Test fun `reconnecting restores blocking for the persisted active mode`() {
        runBlocking {
            AppStateRepository.getInstance(app).update {
                AppState(modes = listOf(mode(id = "m1", apps = listOf("com.social"))),
                         activeModes = setOf("m1"))
            }
        }
        shadowOf(app).clearStartedServices()   // ignore the write's own sync

        connectAccessibilityService()

        val intent = lastStartedService()
        assertNotNull("accessibility reconnect must restart the blocker", intent)
        assertEquals(
            setOf("com.social"),
            intent!!.getStringArrayListExtra("blocked_apps")!!.toSet()
        )
        assertEquals(setOf("m1"), intent.getStringArrayListExtra("active_mode_ids")!!.toSet())
    }

    /** Only the time since the last look counts. Setting the phone's clock back must not stop this for days. */
    @Test fun `an app switch keeps reviving a missing blocker whatever the wall clock does`() {
        runBlocking {
            AppStateRepository.getInstance(app).update {
                AppState(modes = listOf(mode(id = "m1", apps = listOf("com.social"))), activeModes = setOf("m1"))
            }
        }
        val service = connectAccessibilityService()
        setDetectorState("lastHealAt", -15_000L)
        fun revived(): Boolean {
            shadowOf(app).clearStartedServices()
            service.get().onAccessibilityEvent(windowEvent(1, "example.home"))
            return shadowOf(app).nextStartedService != null
        }
        assertTrue(revived())
        assertFalse("at most every 15 s", revived())
        ShadowSystemClock.advanceBy(Duration.ofSeconds(15))
        assertTrue(revived())
        service.destroy()
    }

    /** It reads the saved state on the main thread, which has a cover to put up right after an app switch. */
    @Test fun `while the blocker runs, an app switch first gets its cover and then the missed timers`() {
        val repo = AppStateRepository.getInstance(app)
        val service = connectAccessibilityService()
        val running = ReflectionHelpers.getStaticField<MutableStateFlow<Boolean>>(BlockerService::class.java, "mutableRunning")
        running.value = true
        fun switchApps() {
            runBlocking {
                repo.update {
                    AppState(modes = listOf(mode(id = "m1", apps = listOf("com.social"))), activeModes = setOf("m1"),
                        timedModeDeactivations = mapOf("m1" to System.currentTimeMillis() - 1_000))
                }
            }
            setDetectorState("lastHealAt", -15_000L)
            service.get().onAccessibilityEvent(windowEvent(1, "example.home"))
            assertEquals("not during the switch", setOf("m1"), repo.current.activeModes)
        }
        try {
            switchApps()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(900))
            assertEquals("the cover can take a while", setOf("m1"), repo.current.activeModes)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            assertEquals(emptySet<String>(), repo.current.activeModes)

            switchApps()
            service.destroy()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
            assertEquals("the service has gone", setOf("m1"), repo.current.activeModes)
        } finally { running.value = false }
    }

    @Test fun `reconnecting with nothing active does not start the blocker`() {
        connectAccessibilityService()
        // No modes, schedules, or reactivations → StateSyncer stops instead.
        assertNotNull(shadowOf(app).nextStoppedService)
    }

    @Test fun `reconnecting marks the detector as running`() {
        connectAccessibilityService()
        assertEquals(true, ForegroundDetectorService.isRunning)
    }
}
