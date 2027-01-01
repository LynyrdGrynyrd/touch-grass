package com.andebugulin.nfcguard.receiver

import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.ClockReading
import com.andebugulin.nfcguard.DayTime
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.Schedule
import com.andebugulin.nfcguard.TimeSlot
import com.andebugulin.nfcguard.data.AppStateRepository
import com.andebugulin.nfcguard.data.ConfigManager
import com.andebugulin.nfcguard.data.DeviceClock
import com.andebugulin.nfcguard.service.BlockerService
import com.andebugulin.nfcguard.testing.FIRST_BOOT
import com.andebugulin.nfcguard.testing.grantOverlayPermission
import com.andebugulin.nfcguard.testing.mode
import com.andebugulin.nfcguard.testing.resetAppStateRepository
import com.andebugulin.nfcguard.testing.seedPersistedState
import com.andebugulin.nfcguard.testing.setDeviceClock
import com.andebugulin.nfcguard.testing.tag
import com.andebugulin.nfcguard.ui.GuardianViewModel
import com.andebugulin.nfcguard.widget.GuardianWidget

import android.app.AlarmManager
import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import java.time.Instant
import java.time.ZoneOffset
import java.util.TimeZone
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * The clock changes while focus is on, with the service dead unless a test says
 * otherwise. Tests cannot move the JVM's clock, so each writes its state while the
 * phone's clock is off by the amount it will move, then puts the clock right.
 */
@RunWith(RobolectricTestRunner::class)
class ClockChangeTest {

    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val repo get() = AppStateRepository.getInstance(app)
    private val alarms get() = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms
    private val zone = TimeZone.getDefault()
    private val minute = 60_000L
    private val hour = 60 * minute

    @Before fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        resetAppStateRepository()
        setRunning(false)
        grantOverlayPermission()
        shadowOf(app).clearStartedServices()
    }

    @After fun tearDown() = TimeZone.setDefault(zone)

    private fun setRunning(running: Boolean) {
        BlockerService::class.java.getDeclaredField("mutableRunning").apply {
            isAccessible = true
            @Suppress("UNCHECKED_CAST")
            (get(null) as MutableStateFlow<Boolean>).value = running
        }
    }

    private fun seed(state: AppState) {
        runBlocking { repo.update { state } }
        shadowOf(app).clearStartedServices()
    }

    private fun system(action: String) = BootReceiver().onReceive(app, Intent(action))
    private fun alarm(action: String) = ScheduleAlarmReceiver().onReceive(app,
        Intent("com.andebugulin.nfcguard.$action").putExtra("mode_id", "m1"))

    private fun assertInFuture(expected: Long, at: Long?) {
        val left = requireNotNull(at) - System.currentTimeMillis()
        assertTrue("$left ms left, expected $expected", abs(left - expected) < 5_000)
    }

    /** Focus with an hour to go on a clock that is [ahead] of the one the app will read next. */
    private fun timed(ahead: Long) = AppState(
        modes = listOf(mode(id = "m1")), activeModes = setOf("m1"), manuallyActivatedModes = setOf("m1"),
        timedModeDeactivations = mapOf("m1" to System.currentTimeMillis() + ahead + hour)
    )

    /** Every day from an hour before the phone's time to an hour after it. */
    private fun running(phoneTime: Long): Schedule {
        val now = Instant.ofEpochMilli(phoneTime).atZone(ZoneOffset.UTC)
        val from = now.minusHours(1)
        val to = now.plusHours(1)
        return Schedule("s1", "Work", TimeSlot((1..7).map { DayTime(it, from.hour, from.minute, to.hour, to.minute) }),
            listOf("m1"), hasEndTime = true)
    }

    @Test fun `a clock change with the service dead keeps focus on and moves its alarm`() {
        for (ahead in listOf(-3 * hour, 3 * hour)) {
            setDeviceClock(ahead)
            seed(timed(ahead))
            setDeviceClock()
            system(Intent.ACTION_TIME_CHANGED)

            assertEquals(setOf("m1"), repo.current.activeModes)
            assertInFuture(hour, repo.current.timedModeDeactivations["m1"])
            val end = repo.current.timedModeDeactivations["m1"]
            assertEquals(1, alarms.count { it.triggerAtMs == end })
            val service = requireNotNull(shadowOf(app).nextStartedService)
            @Suppress("DEPRECATION")
            assertEquals(mapOf("m1" to end), service.getSerializableExtra("timed_mode_deactivations"))
        }
    }

    @Test fun `an alarm that fires early re-arms instead of ending focus`() {
        setDeviceClock(ahead = -3 * hour)
        seed(timed(-3 * hour))
        setDeviceClock()
        alarm("TIMED_DEACTIVATE_MODE")
        assertEquals(setOf("m1"), repo.current.activeModes)
        assertEquals(1, alarms.count { it.triggerAtMs == repo.current.timedModeDeactivations["m1"] })
    }

    @Test fun `a schedule whose start alarm was lost starts with the next check`() {
        setDeviceClock()
        seed(AppState(modes = listOf(mode(id = "m1")), schedules = listOf(running(System.currentTimeMillis()))))
        ScheduleAlarmReceiver.catchUpMissedTransitions(app)
        assertEquals(setOf("m1"), repo.current.activeModes)
    }

    /** The clock makes this [change] after the catch-up has looked at it once. */
    private fun catchUp(state: AppState, change: (ClockReading) -> ClockReading) {
        setDeviceClock()
        seed(state)
        val phone = DeviceClock.read
        var looks = 0
        DeviceClock.read = { if (looks++ == 0) phone(it) else change(phone(it)) }
        ScheduleAlarmReceiver.catchUpMissedTransitions(app)
    }

    private fun setBack(clock: ClockReading) = clock.copy(wall = clock.wall - 2 * hour)

    @Test fun `a clock set back during the catch-up ends only the timer that was due`() {
        val now = System.currentTimeMillis()
        catchUp(AppState(modes = listOf(mode(id = "m1"), mode(id = "m2")), activeModes = setOf("m1", "m2"),
            manuallyActivatedModes = setOf("m1", "m2"),
            timedModeDeactivations = mapOf("m1" to now, "m2" to now + hour)), ::setBack)
        assertEquals(mapOf("m2" to now - hour), repo.current.timedModeDeactivations)
        assertEquals(setOf("m2"), repo.current.activeModes)
    }

    @Test fun `a clock set back during the catch-up leaves a running schedule its end`() {
        val now = System.currentTimeMillis()
        catchUp(AppState(modes = listOf(mode(id = "m1"), mode(id = "m2")), schedules = listOf(running(now)),
            activeModes = setOf("m1", "m2"), manuallyActivatedModes = setOf("m2"), activeSchedules = setOf("s1"),
            scheduleLastStartedAt = mapOf("s1" to now - hour), timedModeDeactivations = mapOf("m2" to now)), ::setBack)
        assertEquals(setOf("m1"), repo.current.activeModes)
        // A schedule ends on the full minute.
        assertEquals(mapOf("s1" to now / minute * minute - hour), repo.current.heldScheduleEnds)
    }

    @Test fun `a clock or time zone set back during the catch-up does not start a schedule early`() {
        for (change in listOf(::setBack, { clock: ClockReading -> clock.copy(zone = "Etc/GMT+2") })) {
            val now = System.currentTimeMillis()
            catchUp(AppState(modes = listOf(mode(id = "m1"), mode(id = "m2")), schedules = listOf(running(now)),
                activeModes = setOf("m2"), manuallyActivatedModes = setOf("m2"),
                timedModeDeactivations = mapOf("m2" to now)), change)
            assertEquals(emptySet<String>(), repo.current.activeModes)
        }
    }

    /** The three places where a person sets a time. A tap waits for other writes, and the clock can change meanwhile. */
    @Test fun `a clock set back between the tap and the save does not lengthen a timer or a break`() {
        val tagged = mode(id = "m1", tagIds = listOf("t1"))
        val unlocked = AppState(modes = listOf(tagged), nfcTags = listOf(tag("t1")))
        val locked = unlocked.copy(activeModes = setOf("m1"), manuallyActivatedModes = setOf("m1"))
        val widget = shadowOf(AppWidgetManager.getInstance(app)).createWidget(GuardianWidget::class.java, R.layout.guardian_widget)
        fun press(button: String) = GuardianWidget().onReceive(app, Intent("com.andebugulin.nfcguard.WIDGET_$button")
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widget))
        seed(unlocked)
        press("DURATION")
        fun lengthOf(state: AppState, tap: (GuardianViewModel) -> Unit): Long {
            setDeviceClock()
            seed(state)
            val viewModel = GuardianViewModel(app)
            if (state == locked) viewModel.handleNfcTag("t1")
            shadowOf(Looper.getMainLooper()).idle()
            setDeviceClock(ahead = -2 * hour)
            tap(viewModel)
            shadowOf(Looper.getMainLooper()).idle()
            val saved = repo.current.timedModeDeactivations + repo.current.timedModeReactivations
            return saved.getValue("m1") - DeviceClock.read(app).wall
        }
        for ((what, length) in mapOf(
            "the widget" to lengthOf(unlocked) { press("ACTIVATE") },
            "a mode" to lengthOf(unlocked) { it.activateMode("m1", 15 * minute) },
            "an unlock" to lengthOf(locked) { it.confirmUnlock(15 * minute) }
        )) assertTrue("$what: $length", length in 15 * minute - 5_000..15 * minute)
    }

    @Test fun `setting the clock back does not lengthen a break`() {
        setDeviceClock(ahead = 2 * hour)
        seed(AppState(modes = listOf(mode(id = "m1")),
            timedModeReactivations = mapOf("m1" to System.currentTimeMillis() + 2 * hour + 5 * minute)))
        setDeviceClock()
        system(Intent.ACTION_TIME_CHANGED)
        assertInFuture(5 * minute, repo.current.timedModeReactivations["m1"])
    }

    @Test fun `a running schedule ignores the end on the new clock and stops at the real one`() {
        // Ninety minutes forward, just past the end, then 61 real minutes. An hour was left.
        val passed = 61 * minute
        val before = System.currentTimeMillis() - 90 * minute - passed
        setDeviceClock(ahead = -90 * minute - passed)
        seed(AppState(modes = listOf(mode(id = "m1")), schedules = listOf(running(before)),
            activeModes = setOf("m1"), activeSchedules = setOf("s1"), scheduleLastStartedAt = mapOf("s1" to before - hour)))
        setDeviceClock(ahead = -passed)
        runBlocking { repo.followClock() }
        val end = repo.current.heldScheduleEnds.getValue("s1")
        // The schedule has whole minutes, so the end is up to a minute before the hour.
        assertTrue(end - (System.currentTimeMillis() - passed) in 58 * minute..60 * minute)
        assertEquals(1, alarms.count { it.triggerAtMs == end })

        for (day in 1..7) ScheduleAlarmReceiver().onReceive(app,
            Intent("com.andebugulin.nfcguard.DEACTIVATE_SCHEDULE").putExtra("schedule_id", "s1").putExtra("day", day))
        assertEquals(setOf("m1"), repo.current.activeModes)

        setDeviceClock(bootedAt = FIRST_BOOT - passed)
        alarm("END_HELD_SCHEDULE")
        assertTrue(repo.current.activeModes.isEmpty())
        assertTrue(repo.current.heldScheduleEnds.isEmpty())
        assertEquals(0, alarms.count { it.triggerAtMs == end })
    }

    @Test fun `turning focus off early leaves no held end behind`() {
        val now = System.currentTimeMillis()
        setDeviceClock(ahead = 10_000)
        seed(AppState(modes = listOf(mode(id = "m1")), schedules = listOf(running(now)), activeModes = setOf("m1"),
            activeSchedules = setOf("s1"), scheduleLastStartedAt = mapOf("s1" to now - hour)))
        setDeviceClock()
        system(Intent.ACTION_TIME_CHANGED)
        assertEquals(setOf("s1"), repo.current.heldScheduleEnds.keys)
        runBlocking { repo.update { it.copy(activeModes = emptySet(), activeSchedules = emptySet(), deactivatedSchedules = setOf("s1")) } }
        assertTrue(repo.current.heldScheduleEnds.isEmpty())
    }

    @Test fun `a new time zone keeps the running schedule and refreshes what the service shows`() {
        val now = System.currentTimeMillis()
        seed(AppState(modes = listOf(mode(id = "m1")), schedules = listOf(running(now)), activeModes = setOf("m1"),
            activeSchedules = setOf("s1"), scheduleLastStartedAt = mapOf("s1" to now - hour)))
        setRunning(true)
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"))
        system(Intent.ACTION_TIMEZONE_CHANGED)
        assertEquals(setOf("m1"), repo.current.activeModes)
        assertTrue(repo.current.heldScheduleEnds.getValue("s1") - now in 58 * minute..60 * minute)
        assertNotNull(shadowOf(app).nextStartedService)
    }

    @Test fun `a change the process never saw is caught when it next runs`() {
        setDeviceClock(ahead = -3 * hour)
        seed(timed(-3 * hour))
        resetAppStateRepository()
        ServiceRestartReceiver().onReceive(app, Intent())
        assertInFuture(hour, repo.current.timedModeDeactivations["m1"])
    }

    @Test fun `a clock changed right after a restart is caught by the reading taken before unlock`() {
        setDeviceClock(ahead = -3 * hour)
        seed(timed(-3 * hour))
        resetAppStateRepository()
        setDeviceClock(ahead = -3 * hour, boot = 2, bootedAt = System.currentTimeMillis())
        BootClockReceiver().onReceive(app, Intent(Intent.ACTION_LOCKED_BOOT_COMPLETED))
        setDeviceClock(boot = 2, bootedAt = System.currentTimeMillis() - minute)
        system(Intent.ACTION_BOOT_COMPLETED)
        // The reading is a minute old on the phone's elapsed clock. That minute is not a jump.
        assertInFuture(hour - minute, repo.current.timedModeDeactivations["m1"])
    }

    @Test fun `network time catches a clock changed while the phone was off`() {
        setDeviceClock(ahead = -3 * hour, networkTime = true)
        seed(timed(-3 * hour))
        resetAppStateRepository()
        setDeviceClock(boot = 2, bootedAt = System.currentTimeMillis(), networkTime = true)
        system(Intent.ACTION_BOOT_COMPLETED)
        assertInFuture(hour, repo.current.timedModeDeactivations["m1"])
    }

    @Test fun `a session from an older version survives the update and the next clock change`() {
        val end = System.currentTimeMillis() - 3 * hour + hour
        seedPersistedState(app, """{"modes":[{"id":"m1","name":"Focus","blockedApps":["com.example.social"]}],
            "activeModes":["m1"],"timedModeDeactivations":{"m1":$end}}""")
        setDeviceClock(ahead = -3 * hour)
        runBlocking { repo.followClock() }
        assertEquals(end, repo.current.timedModeDeactivations["m1"])
        setDeviceClock()
        system(Intent.ACTION_TIME_CHANGED)
        assertInFuture(hour, repo.current.timedModeDeactivations["m1"])
    }

    @Test fun `an unreadable clock record starts again without touching focus`() {
        seed(timed(0))
        val state = repo.current
        app.getSharedPreferences("guardian_prefs", Context.MODE_PRIVATE).edit().putString("clock_anchor", "{").commit()
        resetAppStateRepository()
        system(Intent.ACTION_TIME_CHANGED)
        assertEquals(state, repo.current)
    }

    @Test fun `checking a steady clock writes nothing`() {
        seed(timed(0))
        val written = mutableListOf<String?>()
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> written += key }
        val prefs = app.getSharedPreferences("guardian_prefs", Context.MODE_PRIVATE)
        prefs.registerOnSharedPreferenceChangeListener(listener)
        repeat(20) { ScheduleAlarmReceiver.catchUpMissedTransitions(app) }
        assertEquals(emptyList<String?>(), written)
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test fun `exports carry no clock record`() {
        setDeviceClock(ahead = -3 * hour)
        val phoneTime = System.currentTimeMillis() - 3 * hour
        seed(AppState(modes = listOf(mode(id = "m1")), schedules = listOf(running(phoneTime)), activeModes = setOf("m1"),
            activeSchedules = setOf("s1"), scheduleLastStartedAt = mapOf("s1" to phoneTime - hour)))
        setDeviceClock()
        system(Intent.ACTION_TIME_CHANGED)
        assertFalse(repo.current.heldScheduleEnds.isEmpty())
        for (export in listOf(ConfigManager.exportToJson(repo.current), ConfigManager.exportToYaml(repo.current))) {
            for (name in listOf("heldScheduleEnds", "bootedAt", "networkOffset", "clock_anchor", "scheduleLastStartedAt"))
                assertFalse(name, name in export)
        }
    }

    @Test fun `Android delivers clock changes and early starts to the manifest receivers`() {
        fun receivers(action: String) = app.packageManager
            .queryBroadcastReceivers(Intent(action).setPackage(app.packageName), 0).map { it.activityInfo.name }
        for (action in listOf(Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED))
            assertEquals(listOf(BootReceiver::class.java.name), receivers(action))
        assertEquals(listOf(BootClockReceiver::class.java.name), receivers(Intent.ACTION_LOCKED_BOOT_COMPLETED))
    }
}
