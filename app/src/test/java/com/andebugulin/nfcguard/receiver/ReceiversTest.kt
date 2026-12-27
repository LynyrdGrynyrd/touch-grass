package com.andebugulin.nfcguard.receiver

import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.Schedule
import com.andebugulin.nfcguard.ScheduleClock
import com.andebugulin.nfcguard.data.AppStateRepository
import com.andebugulin.nfcguard.service.BlockerService
import com.andebugulin.nfcguard.testing.grantOverlayPermission
import com.andebugulin.nfcguard.testing.mode
import com.andebugulin.nfcguard.testing.resetAppStateRepository
import com.andebugulin.nfcguard.testing.schedule

import android.app.AlarmManager
import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlarmManager

/**
 * Receivers are thin adapters: read extras, call a pure transform through the
 * repository, and let `StateSyncer` dispatch. These tests assert the adapter
 * wiring — that the right action reaches the right transform and that state
 * actually changes — not the transform maths, which `:domain` already covers.
 */
@RunWith(RobolectricTestRunner::class)
class ReceiversTest {

    private val app: Application get() = ApplicationProvider.getApplicationContext()

    @Before fun setUp() {
        resetAppStateRepository()
        // A receiver restart test starts with a dead service, even if Robolectric
        // reused the JVM sandbox from a test that previously created a service.
        setRunning(false)
        grantOverlayPermission()
        shadowOf(app).clearStartedServices()
    }

    private fun setRunning(running: Boolean) {
        BlockerService::class.java.getDeclaredField("mutableRunning").apply {
            isAccessible = true
            @Suppress("UNCHECKED_CAST")
            (get(null) as MutableStateFlow<Boolean>).value = running
        }
    }

    private fun seed(state: AppState) = runBlocking {
        AppStateRepository.getInstance(app).update { state }
    }

    private fun send(action: String, block: Intent.() -> Unit = {}) {
        ScheduleAlarmReceiver().onReceive(app, Intent(action).apply(block))
    }

    private fun lastStartedService(): Intent? {
        var last: Intent? = null
        while (true) last = shadowOf(app).nextStartedService ?: break
        return last
    }

    @Test fun `exact alarm grant replaces delayed alarms without restarting an unchanged block`() {
        val manager = shadowOf(app.getSystemService(AlarmManager::class.java))
        val grant = Intent(AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED)
        val later = System.currentTimeMillis() + 600_000L
        val state = AppState(
            modes = listOf(mode(id = "m1"), mode(id = "paused")),
            activeModes = setOf("m1"),
            timedModeDeactivations = mapOf("m1" to later),
            timedModeReactivations = mapOf("paused" to later),
            schedules = listOf(schedule(day = LocalDate.now().plusDays(2).dayOfWeek.value))
        )
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        seed(state)
        shadowOf(app).clearStartedServices()
        setRunning(true)
        val delayed = manager.scheduledAlarms.toList()
        assertEquals(5, delayed.size)
        assertTrue(delayed.none { it.windowLengthMs == 0L })
        BootReceiver().onReceive(app, grant)
        assertEquals(delayed, manager.scheduledAlarms.toList())

        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        repeat(2) { BootReceiver().onReceive(app, grant) }
        assertEquals(5, manager.scheduledAlarms.size) // start, end, stop, resume, watchdog
        assertTrue(manager.scheduledAlarms.all { it.windowLengthMs == 0L })
        assertEquals(state, AppStateRepository.getInstance(app).current)
        assertEquals(null, lastStartedService())
    }

    @Test fun `regrant requests a missing blocker immediately`() {
        val state = AppState(modes = listOf(mode(id = "m1")), activeModes = setOf("m1"))
        seed(state)
        shadowOf(app).clearStartedServices()
        val grant = Intent(AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED)
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        BootReceiver().onReceive(app, grant)
        assertEquals(null, lastStartedService())

        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        BootReceiver().onReceive(app, grant)
        val restart = shadowOf(app).nextStartedService
        assertEquals(listOf("m1"), restart?.getStringArrayListExtra("active_mode_ids"))
        assertEquals(null, lastStartedService())
        assertEquals(state, AppStateRepository.getInstance(app).current)
    }

    @Test fun `a due resume on grant dispatches only one start`() {
        seed(AppState(modes = listOf(mode(id = "m1")), timedModeReactivations = mapOf("m1" to 1L)))
        shadowOf(app).clearStartedServices()
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        BootReceiver().onReceive(app, Intent(AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED))
        val restart = shadowOf(app).nextStartedService
        assertEquals(listOf("m1"), restart?.getStringArrayListExtra("active_mode_ids"))
        assertEquals(null, lastStartedService())
    }

    @Test fun `exact alarm grant catches up overdue timers before rearming`() {
        seed(AppState(modes = listOf(mode(id = "m1")), activeModes = setOf("m1"),
            timedModeDeactivations = mapOf("m1" to 1L)))
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        BootReceiver().onReceive(app, Intent(AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED))
        val after = AppStateRepository.getInstance(app).current
        assertTrue(after.activeModes.isEmpty())
        assertTrue(after.timedModeDeactivations.isEmpty())
        assertTrue(shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms.isEmpty())
    }

    @Test fun `exact alarm grant with no sessions schedules nothing`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        BootReceiver().onReceive(app, Intent(AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED))
        assertTrue(shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms.isEmpty())
        assertEquals(null, lastStartedService())
    }

    // ─── timed mode alarms ────────────────────────────────────────────────

    @Test fun `timed deactivate removes the mode from active state`() {
        seed(AppState(
            modes = listOf(mode(id = "m1")),
            activeModes = setOf("m1"),
            timedModeDeactivations = mapOf("m1" to 1L)
        ))

        send("com.andebugulin.nfcguard.TIMED_DEACTIVATE_MODE") { putExtra("mode_id", "m1") }

        val after = AppStateRepository.getInstance(app).current
        assertFalse("mode should be deactivated", after.activeModes.contains("m1"))
        assertFalse("timer entry should be cleared", after.timedModeDeactivations.containsKey("m1"))
    }

    @Test fun `timed reactivate restores the mode`() {
        seed(AppState(
            modes = listOf(mode(id = "m1")),
            activeModes = emptySet(),
            timedModeReactivations = mapOf("m1" to 1L)
        ))

        send("com.andebugulin.nfcguard.TIMED_REACTIVATE_MODE") { putExtra("mode_id", "m1") }

        val after = AppStateRepository.getInstance(app).current
        assertTrue("mode should be re-activated", after.activeModes.contains("m1"))
        assertFalse(after.timedModeReactivations.containsKey("m1"))
    }

    @Test fun `a queued alarm cannot end a new session or resume a cancelled break`() {
        val state = AppState(
            modes = listOf(mode(id = "active"), mode(id = "off")),
            activeModes = setOf("active")
        )
        seed(state)

        send("com.andebugulin.nfcguard.TIMED_DEACTIVATE_MODE") { putExtra("mode_id", "active") }
        send("com.andebugulin.nfcguard.TIMED_REACTIVATE_MODE") { putExtra("mode_id", "off") }

        assertEquals(state, AppStateRepository.getInstance(app).current)
    }

    @Test fun `old alarms respect extended session and break deadlines`() {
        val later = System.currentTimeMillis() + 600_000
        val state = AppState(
            modes = listOf(mode(id = "active"), mode(id = "paused")),
            activeModes = setOf("active"),
            timedModeDeactivations = mapOf("active" to later),
            timedModeReactivations = mapOf("paused" to later),
            pausedModeRemainingMs = mapOf("paused" to 60_000L)
        )
        seed(state)

        send("com.andebugulin.nfcguard.TIMED_DEACTIVATE_MODE") { putExtra("mode_id", "active") }
        send("com.andebugulin.nfcguard.TIMED_REACTIVATE_MODE") { putExtra("mode_id", "paused") }

        assertEquals(state, AppStateRepository.getInstance(app).current)
    }

    @Test fun `a delayed resume cannot restart a schedule that ended during a break`() {
        val yesterday = ScheduleClock.previousDay(ScheduleClock.momentOf(System.currentTimeMillis()).day)
        seed(AppState(
            modes = listOf(mode()),
            schedules = listOf(schedule(day = yesterday)),
            deactivatedSchedules = setOf("s1"),
            scheduleLastStartedAt = mapOf("s1" to 1L),
            timedModeReactivations = mapOf("m1" to 2L)
        ))

        send("com.andebugulin.nfcguard.TIMED_REACTIVATE_MODE") { putExtra("mode_id", "m1") }

        val after = AppStateRepository.getInstance(app).current
        assertTrue(after.activeModes.isEmpty())
        assertTrue(after.timedModeReactivations.isEmpty())
        assertTrue(after.deactivatedSchedules.isEmpty())
    }

    @Test fun `an alarm for an unknown mode is harmless`() {
        seed(AppState(modes = listOf(mode(id = "m1")), activeModes = setOf("m1")))

        send("com.andebugulin.nfcguard.TIMED_DEACTIVATE_MODE") { putExtra("mode_id", "ghost") }

        assertTrue(AppStateRepository.getInstance(app).current.activeModes.contains("m1"))
    }

    @Test fun `an alarm with no mode id does not crash`() {
        seed(AppState(modes = listOf(mode(id = "m1")), activeModes = setOf("m1")))
        send("com.andebugulin.nfcguard.TIMED_DEACTIVATE_MODE")
        assertTrue(AppStateRepository.getInstance(app).current.activeModes.contains("m1"))
    }

    // ─── calendar alarms ──────────────────────────────────────────────────

    private fun manualFocus(schedule: Schedule) = AppState(
        modes = listOf(mode()), schedules = listOf(schedule), activeModes = setOf("m1"),
        manuallyActivatedModes = setOf("m1")
    )

    private fun sendEnd(date: LocalDate, triggerAt: Long? = null, weekdayOnly: Boolean = false) {
        send("com.andebugulin.nfcguard.DEACTIVATE_SCHEDULE") {
            putExtra("schedule_id", "s1")
            putExtra("day", date.dayOfWeek.value)
            if (!weekdayOnly) putExtra("start_day", date.toEpochDay())
            if (triggerAt != null) putExtra("trigger_at", triggerAt)
        }
    }

    @Test fun `removed weekday cancels both alarms and an in-flight end cannot stop manual focus`() {
        val yesterday = LocalDate.now().minusDays(1)
        val before = schedule(day = yesterday.dayOfWeek.value)
        val remaining = schedule(day = yesterday.plusDays(1).dayOfWeek.value)
        val combined = before.copy(timeSlot = before.timeSlot.copy(
            dayTimes = before.timeSlot.dayTimes + remaining.timeSlot.dayTimes
        ))
        seed(manualFocus(combined))
        val manager = shadowOf(app.getSystemService(AlarmManager::class.java))
        val all = manager.scheduledAlarms.size
        val edited = manualFocus(remaining)
        seed(edited)
        assertEquals(all - 2, manager.scheduledAlarms.size)

        sendEnd(yesterday)
        assertEquals(edited, AppStateRepository.getInstance(app).current)
        assertEquals(all - 2, manager.scheduledAlarms.size)
    }

    @Test fun `an edited deadline rejects the old end even when both times are past`() {
        val yesterday = LocalDate.now().minusDays(1)
        val edited = manualFocus(schedule(day = yesterday.dayOfWeek.value, endHour = 11))
        val start = yesterday.atStartOfDay(ZoneId.systemDefault())
        seed(edited)
        sendEnd(yesterday, start.withHour(10).toInstant().toEpochMilli())
        assertEquals(edited, AppStateRepository.getInstance(app).current)
        sendEnd(yesterday, start.withHour(11).toInstant().toEpochMilli())
        assertTrue(AppStateRepository.getInstance(app).current.activeModes.isEmpty())
    }

    @Test fun `disabled ends are retired and cannot re-arm themselves`() {
        val yesterday = LocalDate.now().minusDays(1)
        val scheduled = schedule(day = yesterday.dayOfWeek.value)
        seed(manualFocus(scheduled))
        val manager = shadowOf(app.getSystemService(AlarmManager::class.java))
        val before = manager.scheduledAlarms.size
        val noEnd = manualFocus(scheduled.copy(hasEndTime = false))
        seed(noEnd)
        assertEquals(before - 1, manager.scheduledAlarms.size)
        sendEnd(yesterday)
        assertEquals(noEnd, AppStateRepository.getInstance(app).current)
        assertEquals(before - 1, manager.scheduledAlarms.size)
    }

    @Test fun `weekday-only alarms honor the current overnight deadline and valid manual ends`() {
        val today = LocalDate.now()
        val overnight = manualFocus(schedule(day = today.dayOfWeek.value, startHour = 22, endHour = 7))
        seed(overnight)
        sendEnd(today, weekdayOnly = true)
        assertEquals(overnight, AppStateRepository.getInstance(app).current)

        val yesterday = today.minusDays(1)
        seed(manualFocus(schedule(day = yesterday.dayOfWeek.value)))
        sendEnd(yesterday, weekdayOnly = true)
        assertTrue(AppStateRepository.getInstance(app).current.activeModes.isEmpty())
    }

    // ─── watchdog ─────────────────────────────────────────────────────────

    @Test fun `watchdog restarts a dead service when modes are active`() {
        seed(AppState(modes = listOf(mode(id = "m1", apps = listOf("com.x"))), activeModes = setOf("m1")))
        shadowOf(app).clearStartedServices()

        send("com.andebugulin.nfcguard.CHECK_SCHEDULE")

        assertNotNull("watchdog should revive the blocker", lastStartedService())
    }

    @Test fun `watchdog does nothing when no modes are active`() {
        seed(AppState(modes = listOf(mode(id = "m1"))))
        shadowOf(app).clearStartedServices()

        send("com.andebugulin.nfcguard.CHECK_SCHEDULE")

        assertEquals(null, lastStartedService())
    }

    @Test fun `watchdog recovers missed deadlines and restores remaining focus time once`() {
        val later = System.currentTimeMillis() + 600_000
        seed(AppState(
            modes = listOf(mode(id = "done"), mode(id = "resume"), mode(id = "waiting")),
            activeModes = setOf("done"),
            timedModeDeactivations = mapOf("done" to 1L),
            timedModeReactivations = mapOf("resume" to 1L, "waiting" to later),
            pausedModeRemainingMs = mapOf("resume" to 60_000L)
        ))

        val before = System.currentTimeMillis()
        send("com.andebugulin.nfcguard.CHECK_SCHEDULE")

        val after = AppStateRepository.getInstance(app).current
        assertEquals(setOf("resume"), after.activeModes)
        assertEquals(mapOf("waiting" to later), after.timedModeReactivations)
        assertEquals(setOf("resume"), after.timedModeDeactivations.keys)
        assertTrue(after.timedModeDeactivations.getValue("resume") >= before + 60_000)
        assertTrue(after.pausedModeRemainingMs.isEmpty())

        send("com.andebugulin.nfcguard.TIMED_REACTIVATE_MODE") { putExtra("mode_id", "resume") }
        assertEquals(after, AppStateRepository.getInstance(app).current)
    }

    @Test fun `watchdog restores monitoring and re-arms while the only mode is paused`() {
        seed(AppState(
            modes = listOf(mode()),
            timedModeReactivations = mapOf("m1" to System.currentTimeMillis() + 600_000)
        ))
        shadowOf(app).clearStartedServices()
        ScheduleAlarmReceiver.cancelWatchdog(app)
        val am = shadowOf(app.getSystemService(android.app.AlarmManager::class.java))
        val before = am.scheduledAlarms.size

        send("com.andebugulin.nfcguard.CHECK_SCHEDULE")

        val service = requireNotNull(lastStartedService())
        assertTrue(service.getStringArrayListExtra("active_mode_ids")!!.isEmpty())
        assertEquals(before + 1, am.scheduledAlarms.size)
    }

    @Test fun `watchdog stops waking the phone after the last timer expires`() {
        seed(AppState(
            modes = listOf(mode()),
            activeModes = setOf("m1"),
            timedModeDeactivations = mapOf("m1" to 1L)
        ))

        send("com.andebugulin.nfcguard.CHECK_SCHEDULE")

        val am = app.getSystemService(android.app.AlarmManager::class.java)
        assertTrue(shadowOf(am).scheduledAlarms.isEmpty())
    }

    // ─── boot ─────────────────────────────────────────────────────────────

    @Test fun `boot restores blocking from persisted state`() {
        seed(AppState(
            modes = listOf(mode(id = "m1", apps = listOf("com.social"))),
            activeModes = setOf("m1")
        ))
        shadowOf(app).clearStartedServices()

        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))

        val intent = lastStartedService()
        assertNotNull("boot must restart the blocker", intent)
        assertEquals(setOf("com.social"), intent!!.getStringArrayListExtra("blocked_apps")!!.toSet())
    }

    @Test fun `boot with a schedule but no active mode still keeps the service alive`() {
        seed(AppState(modes = listOf(mode(id = "m1")), schedules = listOf(schedule())))
        shadowOf(app).clearStartedServices()

        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))

        assertNotNull(lastStartedService())
    }

    @Test fun `service restart receiver re-syncs from state`() {
        seed(AppState(modes = listOf(mode(id = "m1", apps = listOf("com.y"))), activeModes = setOf("m1")))
        shadowOf(app).clearStartedServices()

        ServiceRestartReceiver().onReceive(app, Intent())

        assertNotNull(lastStartedService())
    }

    @Test fun `a restart then a late skipped alarm leaves focus unchanged`() {
        val date = LocalDate.now()
        val scheduled = schedule(day = date.dayOfWeek.value)
        val state = AppState(modes = listOf(mode()), schedules = listOf(scheduled),
            skippedScheduleStarts = mapOf(scheduled.id to setOf(date.toEpochDay())))
        seed(state)
        resetAppStateRepository()
        send("com.andebugulin.nfcguard.ACTIVATE_SCHEDULE") {
            putExtra("schedule_id", scheduled.id)
            putExtra("day", date.dayOfWeek.value)
            putExtra("start_day", date.toEpochDay())
        }
        assertEquals(state, AppStateRepository.getInstance(app).current)
    }
}
