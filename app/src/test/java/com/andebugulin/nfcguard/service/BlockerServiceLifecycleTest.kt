package com.andebugulin.nfcguard.service

import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.andebugulin.nfcguard.BlockMode
import com.andebugulin.nfcguard.data.AppStateRepository
import com.andebugulin.nfcguard.receiver.ServiceRestartReceiver
import com.andebugulin.nfcguard.testing.grantOverlayPermission
import com.andebugulin.nfcguard.testing.mode
import com.andebugulin.nfcguard.testing.resetAppStateRepository
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.shadows.ShadowProcess
import org.robolectric.shadows.ShadowSystemClock

/**
 * The service's own lifecycle — the part of `BlockerService` its collaborators'
 * suites cannot reach.
 *
 * TESTS.md had this down as effectively untestable, on the grounds that
 * starting the service kills the process. That is true of *instrumentation*:
 * Android answers a late `startForeground` with
 * `ForegroundServiceDidNotStartInTimeException` and takes the app down with it.
 * It is not true on the JVM, where Robolectric drives the lifecycle directly
 * and no foreground-service deadline applies.
 *
 * What that buys: the intent contract `StateSyncer` writes is pinned at both
 * ends (`StateSyncerTest` asserts what is sent, this asserts what is read), the
 * notification the user actually sees is asserted rather than assumed, and the
 * restart-on-death guard is checked in both directions.
 */
@RunWith(RobolectricTestRunner::class)
class BlockerServiceLifecycleTest {

    private val app: Application get() = ApplicationProvider.getApplicationContext()

    private val notificationManager
        get() = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private val alarmManager
        get() = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    @Before fun setUp() {
        resetAppStateRepository()
        grantOverlayPermission()
        if (Build.VERSION.SDK_INT < 33) {
            // AndroidX uses a signature permission for non-exported receivers
            // on older Android versions. Robolectric doesn't grant the app its
            // own permission at install time. check-release.sh checks both
            // declarations in the packaged app.
            shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        }
    }

    /** The extras exactly as `BlockerService.start` writes them. */
    private fun intentFor(
        blockedApps: Set<String> = setOf("com.example.social"),
        blockMode: BlockMode = BlockMode.BLOCK_SELECTED,
        activeModeIds: Set<String> = setOf("m1"),
        manuallyActivated: Set<String> = setOf("m1"),
        timedDeactivations: Map<String, Long> = emptyMap(),
        modeNames: Map<String, String> = mapOf("m1" to "Deep Work"),
        timedReactivations: Map<String, Long> = emptyMap()
    ) = Intent(app, BlockerService::class.java).apply {
        putStringArrayListExtra("blocked_apps", ArrayList(blockedApps))
        putExtra("block_mode", blockMode.name)
        putStringArrayListExtra("active_mode_ids", ArrayList(activeModeIds))
        putStringArrayListExtra("manually_activated_mode_ids", ArrayList(manuallyActivated))
        putExtra("timed_mode_deactivations", HashMap(timedDeactivations))
        putExtra("mode_names", HashMap(modeNames))
        putExtra("timed_mode_reactivations", HashMap(timedReactivations))
    }

    private var started: ServiceController<BlockerService>? = null

    private fun start(intent: Intent = intentFor()): ServiceController<BlockerService> =
        Robolectric.buildService(BlockerService::class.java, intent).create().startCommand(0, 0)
            .also { started = it }

    @After fun releaseMonitor() {
        if (BlockerService.isRunning()) started?.destroy()
    }

    private fun postedNotification(): Notification =
        requireNotNull(shadowOf(notificationManager).getNotification(1)) {
            "the service posted no notification"
        }

    private fun title() = postedNotification().extras.getString(Notification.EXTRA_TITLE)
    private fun text() = postedNotification().extras.getString(Notification.EXTRA_TEXT)

    // ---------------- lifecycle ----------------

    @Test fun `creating the service marks it running`() {
        val controller = Robolectric.buildService(BlockerService::class.java).create()

        assertTrue(BlockerService.isRunning())
        assertTrue(BlockerService.running.value)
        controller.destroy()
    }

    @Test fun `the display and clock receiver follows the service lifecycle`() {
        val actions = listOf(Intent.ACTION_SCREEN_OFF, Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT,
            Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED)
        fun receivers() = shadowOf(app).registeredReceivers
            .filter { it.intentFilter.hasAction(Intent.ACTION_SCREEN_ON) }.toSet()
        val before = receivers()
        val controller = Robolectric.buildService(BlockerService::class.java).create()
        try {
            val filter = (receivers() - before).single().intentFilter
            for (action in actions) assertTrue("Missing $action", filter.hasAction(action))
        } finally {
            controller.destroy()
        }
        assertEquals(before, receivers())
    }

    @Config(sdk = [26, 29, 33, 34])
    @Test fun `creating the service goes to the foreground with a notification`() {
        val controller = Robolectric.buildService(BlockerService::class.java).create()

        assertNotNull(
            "a foreground service must post a notification or Android kills it",
            shadowOf(controller.get()).lastForegroundNotification
        )
        controller.destroy()
    }

    /**
     * START_STICKY is what gets the service recreated after the system kills
     * it — the difference between blocking surviving memory pressure and
     * silently stopping.
     */
    @Test fun `the service asks to be restarted if the system kills it`() {
        val controller = Robolectric.buildService(BlockerService::class.java, intentFor()).create()
        val result = controller.get().onStartCommand(intentFor(), 0, 0)
        controller.destroy()

        assertEquals(Service.START_STICKY, result)
    }

    @Test fun `destroying the service stops it reporting as running`() {
        val controller = start()

        controller.destroy()

        assertFalse(BlockerService.isRunning())
        assertFalse(BlockerService.running.value)
    }

    // ---------------- what the user sees ----------------

    @Test fun `with a mode active the notification says so`() {
        start()

        assertEquals("TOUCH GRASS ACTIVE", title())
    }

    @Test fun `with nothing active it reports that it is only watching`() {
        start(intentFor(activeModeIds = emptySet(), manuallyActivated = emptySet()))

        assertEquals("TOUCH GRASS MONITORING", title())
        assertEquals("Waiting for scheduled modes", text())
    }

    /** An NFC unlock leaves the mode paused rather than off; the notification distinguishes them. */
    @Test fun `a mode paused by an NFC unlock is reported as paused, not off`() {
        start(
            intentFor(
                activeModeIds = emptySet(),
                manuallyActivated = emptySet(),
                timedReactivations = mapOf("m1" to System.currentTimeMillis() + 600_000)
            )
        )

        assertEquals("TOUCH GRASS PAUSED", title())
    }

    @Test fun `the notification counts manual and scheduled modes separately`() {
        start(
            intentFor(
                activeModeIds = setOf("m1", "m2"),
                manuallyActivated = setOf("m1"),
                modeNames = mapOf("m1" to "Deep Work", "m2" to "Sleep")
            )
        )

        val text = requireNotNull(text())
        assertTrue("expected a mode count, got: $text", text.contains("2 MODES"))
        assertTrue("expected the manual one counted, got: $text", text.contains("1 manual"))
        assertTrue("expected the scheduled one counted, got: $text", text.contains("1 scheduled"))
    }

    // ---------------- surviving death ----------------

    private fun seedActiveMode() = runBlocking {
        AppStateRepository.getInstance(app).update {
            it.copy(modes = listOf(mode(id = "m1", name = "Deep Work")), activeModes = setOf("m1"))
        }
    }

    private fun scheduledAlarmCount() = shadowOf(alarmManager).scheduledAlarms.size
    private fun clearAlarms() = (shadowOf(alarmManager).scheduledAlarms - guards())
        .forEach { alarmManager.cancel(requireNotNull(it.operation)) }
    private fun restartIsScheduled() = shadowOf(alarmManager).scheduledAlarms.any {
        shadowOf(it.operation).savedIntent.component?.className == ServiceRestartReceiver::class.java.name
    }

    @Test fun `swiping the app away schedules the service back`() {
        seedActiveMode()
        val controller = start()
        clearAlarms()

        controller.get().onTaskRemoved(null)

        assertTrue("blocking must survive the user swiping the task away", restartIsScheduled())
        controller.destroy()
    }

    /**
     * The other direction, and the one that matters for battery and for not
     * surprising the user: with nothing active there is nothing to restart.
     */
    @Test fun `with nothing active it does not resurrect itself`() {
        val controller = start(intentFor(activeModeIds = emptySet(), manuallyActivated = emptySet()))
        clearAlarms()

        controller.get().onTaskRemoved(null)

        assertEquals(0, scheduledAlarmCount())
        controller.destroy()
    }

    @Test fun `being destroyed while a mode is active also schedules a restart`() {
        seedActiveMode()
        val controller = start()
        clearAlarms()

        controller.destroy()

        assertTrue(restartIsScheduled())
    }

    /** Broadcasts don't reach a process that was killed twice in a row, so this alarm starts the service itself. */
    private fun guards() = shadowOf(alarmManager).scheduledAlarms.filter { shadowOf(it.operation).isForegroundService }
    private fun guardIntent(): Intent = shadowOf(guards().single().operation).savedIntent
    private fun startAndGuard(intent: Intent = intentFor()): ServiceController<BlockerService> = start(intent).also {
        val deadline = System.nanoTime() + 5_000_000_000
        while (guards().isEmpty()) {
            check(System.nanoTime() < deadline) { "no alarm" }
            Thread.sleep(5)
        }
    }

    @Config(sdk = [26, 34])
    @Test fun `for the first minutes an alarm is always just ahead`() {
        if (Build.VERSION.SDK_INT >= 31) ShadowAlarmManager.setCanScheduleExactAlarms(true)
        seedActiveMode()
        val service = startAndGuard().get()
        val worker = StandardTestDispatcher()
        val guarding = CoroutineScope(worker).async { service.guardStart() }
        for (second in 0 until 150) {
            worker.scheduler.runCurrent()
            val alarm = guards().single()
            assertTrue("$second s", alarm.triggerAtTime - System.currentTimeMillis() in 5_000L..15_000L)
            assertEquals("exact", 0L, alarm.windowLengthMs)
            ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
            worker.scheduler.advanceTimeBy(1_000)
        }
        clearAlarms()
        worker.scheduler.advanceTimeBy(10_000)
        assertTrue(guarding.isCompleted && guards().isEmpty())
        assertEquals("the 15-minute check may have been dropped", 1, scheduledAlarmCount())
    }

    /** With the service's own threads and the real clock. `BlockerServiceTickTest` has the cases. */
    @Test fun `the service ends the process when its main thread hangs below a cover`() {
        seedActiveMode()
        start()
        ShadowProcess.clearKilledProcesses()
        CoversUp.onViewAttachedToWindow(View(app))
        val deadline = System.nanoTime() + 30_000_000_000
        while (!ShadowProcess.wasKilled(Process.myPid())) {
            check(System.nanoTime() < deadline) { "still running" }
            Thread.sleep(50)
        }
    }

    @Test fun `after a kill the alarm brings blocking back`() {
        seedActiveMode()
        startAndGuard()
        val alarm = guardIntent()
        releaseMonitor()
        assertTrue("nothing left to guard", guards().isEmpty())

        start(alarm)
        assertEquals("TOUCH GRASS ACTIVE", title())
    }

    @Test fun `an alarm that reaches a living service changes nothing`() {
        seedActiveMode()
        val controller = startAndGuard(intentFor(activeModeIds = setOf("m1", "m2")))
        assertEquals(Service.START_STICKY, controller.get().onStartCommand(guardIntent(), 0, 2))
        assertTrue("not read again from the saved state, which has one", requireNotNull(text()).contains("2 MODES"))
        assertFalse(shadowOf(controller.get()).isStoppedBySelf)
    }

    @Test fun `an alarm that comes after focus has ended leaves no service behind`() {
        seedActiveMode()
        startAndGuard()
        val alarm = guardIntent()
        releaseMonitor()
        runBlocking { AppStateRepository.getInstance(app).update { it.copy(activeModes = emptySet()) } }
        assertTrue(shadowOf(start(alarm).get()).isStoppedBySelf)
    }
}
