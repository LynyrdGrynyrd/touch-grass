package com.andebugulin.nfcguard.sync

import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.BlockMode
import com.andebugulin.nfcguard.testing.grantOverlayPermission
import com.andebugulin.nfcguard.testing.mode
import com.andebugulin.nfcguard.testing.resetAppStateRepository
import com.andebugulin.nfcguard.testing.schedule

import android.app.Application
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSettings

/**
 * `StateSyncer` is the only place allowed to dispatch `BlockerService.start`,
 * so the exact arguments it computes are load-bearing: ALLOW/BLOCK polarity,
 * the app union, and the keep-alive-vs-stop decision.
 */
@RunWith(RobolectricTestRunner::class)
class StateSyncerTest {

    private val app: Application get() = ApplicationProvider.getApplicationContext()

    @Before fun setUp() {
        resetAppStateRepository()
        grantOverlayPermission()
        shadowOf(app).clearStartedServices()
    }

    /** Last service Intent StateSyncer dispatched, or null if it started none. */
    private fun startedService(): Intent? {
        var last: Intent? = null
        while (true) last = shadowOf(app).nextStartedService ?: break
        return last
    }

    private fun apps(i: Intent) = i.getStringArrayListExtra("blocked_apps")!!.toSet()
    private fun blockMode(i: Intent) = i.getStringExtra("block_mode")
    private fun activeIds(i: Intent) = i.getStringArrayListExtra("active_mode_ids")!!.toSet()

    // ─── service start / stop decision ────────────────────────────────────

    @Test fun `nothing active and nothing pending stops the service`() {
        StateSyncer.sync(app, AppState())

        assertNull("no service should start", startedService())
        assertNotNull("service should be stopped", shadowOf(app).nextStoppedService)
    }

    @Test fun `no active modes but a schedule keeps the service alive`() {
        StateSyncer.sync(app, AppState(schedules = listOf(schedule())))

        val intent = startedService()
        assertNotNull("service must stay alive to watch the schedule", intent)
        assertEquals(emptySet<String>(), apps(intent!!))
        assertEquals(emptySet<String>(), activeIds(intent))
    }

    @Test fun `no active modes but a pending reactivation keeps the service alive`() {
        StateSyncer.sync(app, AppState(timedModeReactivations = mapOf("m1" to 123L)))
        assertNotNull(startedService())
    }

    /** Otherwise it would go on with the old rules. */
    @Test fun `the end of focus reaches the service without the permission to draw over other apps`() {
        val schedules = AppState(schedules = listOf(schedule()), modes = listOf(mode(id = "m1")))
        ShadowSettings.setCanDrawOverlays(false)

        StateSyncer.sync(app, schedules.copy(activeModes = setOf("m1")))
        assertNull("a block cannot start without it", startedService())
        StateSyncer.sync(app, schedules)
        assertEquals(emptySet<String>(), activeIds(requireNotNull(startedService())))
        assertNull(shadowOf(app).nextStoppedService)

        val refused = object : ContextWrapper(app) {
            override fun startForegroundService(service: Intent?) = throw IllegalStateException("not from the background")
        }
        StateSyncer.sync(refused, schedules)
        assertNotNull("Android refuses to start it, so it has to end", shadowOf(app).nextStoppedService)
        ShadowSettings.setCanDrawOverlays(true)
        StateSyncer.sync(refused, schedules.copy(activeModes = setOf("m1")))
        assertNull("one that still blocks goes on", shadowOf(app).nextStoppedService)
    }

    // ─── polarity and app union ───────────────────────────────────────────

    @Test fun `single BLOCK mode passes its apps through as BLOCK_SELECTED`() {
        StateSyncer.sync(app, AppState(
            modes = listOf(mode(id = "m1", apps = listOf("com.a", "com.b"))),
            activeModes = setOf("m1")
        ))

        val intent = startedService()!!
        assertEquals("BLOCK_SELECTED", blockMode(intent))
        assertEquals(setOf("com.a", "com.b"), apps(intent))
        assertEquals(setOf("m1"), activeIds(intent))
    }

    @Test fun `two active BLOCK modes union their blocklists`() {
        StateSyncer.sync(app, AppState(
            modes = listOf(
                mode(id = "m1", apps = listOf("com.a")),
                mode(id = "m2", apps = listOf("com.b"))
            ),
            activeModes = setOf("m1", "m2")
        ))

        assertEquals(setOf("com.a", "com.b"), apps(startedService()!!))
    }

    @Test fun `ALLOW mode wins over BLOCK and contributes only its own apps`() {
        StateSyncer.sync(app, AppState(
            modes = listOf(
                mode(id = "block", apps = listOf("com.blocked"), blockMode = BlockMode.BLOCK_SELECTED),
                mode(id = "allow", apps = listOf("com.allowed"), blockMode = BlockMode.ALLOW_SELECTED)
            ),
            activeModes = setOf("block", "allow")
        ))

        val intent = startedService()!!
        assertEquals("ALLOW_SELECTED", blockMode(intent))
        assertEquals(
            "apps from the BLOCK mode must not leak into the allowlist",
            setOf("com.allowed"), apps(intent)
        )
    }

    @Test fun `inactive modes do not contribute apps`() {
        StateSyncer.sync(app, AppState(
            modes = listOf(
                mode(id = "on", apps = listOf("com.on")),
                mode(id = "off", apps = listOf("com.off"))
            ),
            activeModes = setOf("on")
        ))

        assertEquals(setOf("com.on"), apps(startedService()!!))
    }

    // ─── timed alarm diffing ──────────────────────────────────────────────

    private fun alarmCount() =
        shadowOf(app.getSystemService(android.app.AlarmManager::class.java)).scheduledAlarms.size

    @Test fun `a newly added deactivation schedules an alarm`() {
        val before = AppState(modes = listOf(mode()), activeModes = setOf("m1"))
        val after = before.copy(timedModeDeactivations = mapOf("m1" to System.currentTimeMillis() + 60_000))

        StateSyncer.sync(app, before, after)
        assert(alarmCount() > 0) { "expected a timed deactivation alarm" }
    }

    @Test fun `an unchanged deactivation does not reschedule`() {
        val at = System.currentTimeMillis() + 60_000
        val state = AppState(
            modes = listOf(mode()), activeModes = setOf("m1"),
            timedModeDeactivations = mapOf("m1" to at)
        )
        // old == new for the map entry → no TimedAlarms call for it
        StateSyncer.sync(app, state, state)
        // Watchdog/schedule alarms may exist; assert only that this is stable.
        val first = alarmCount()
        StateSyncer.sync(app, state, state)
        assertEquals(first, alarmCount())
    }

    @Test fun `stop and resume alarms keep their identities and change independently`() {
        val manager = shadowOf(app.getSystemService(android.app.AlarmManager::class.java))
        val now = System.currentTimeMillis()
        val both = AppState(
            timedModeDeactivations = mapOf("m1" to now + 60_000),
            timedModeReactivations = mapOf("m1" to now + 120_000)
        )
        TimedAlarms.sync(app, AppState(), both)

        val alarms = manager.scheduledAlarms.associate { alarm ->
            val operation = shadowOf(requireNotNull(alarm.operation))
            assertEquals("m1", operation.savedIntent.getStringExtra("mode_id"))
            operation.savedIntent.action to operation.requestCode
        }
        assertEquals(mapOf(
            "com.andebugulin.nfcguard.TIMED_DEACTIVATE_MODE" to "timed_m1".hashCode(),
            "com.andebugulin.nfcguard.TIMED_REACTIVATE_MODE" to "reactivate_m1".hashCode()
        ), alarms)

        val extended = AppState(timedModeReactivations = mapOf("m1" to now + 180_000))
        TimedAlarms.sync(app, both, extended)
        assertEquals(now + 180_000, manager.scheduledAlarms.single().triggerAtMs)

        TimedAlarms.sync(app, extended, AppState())
        assertEquals(0, alarmCount())
    }

    @Test fun `sync is idempotent for the same state`() {
        val state = AppState(modes = listOf(mode()), activeModes = setOf("m1"))
        StateSyncer.sync(app, state)
        val a = startedService()
        StateSyncer.sync(app, state)
        val b = startedService()
        assertEquals(apps(a!!), apps(b!!))
        assertEquals(blockMode(a), blockMode(b))
    }
}
