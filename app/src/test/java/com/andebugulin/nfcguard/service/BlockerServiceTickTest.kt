package com.andebugulin.nfcguard.service

import android.accessibilityservice.AccessibilityService
import android.app.AppOpsManager
import android.app.Application
import android.app.KeyguardManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Rect
import android.media.AudioManager
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.telecom.TelecomManager
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.view.descendants
import androidx.test.core.app.ApplicationProvider
import com.andebugulin.nfcguard.BlockDecider
import com.andebugulin.nfcguard.BlockMode
import com.andebugulin.nfcguard.Mode
import com.andebugulin.nfcguard.data.AppStateRepository
import com.andebugulin.nfcguard.receiver.BootReceiver
import com.andebugulin.nfcguard.testing.connectAccessibilityService
import com.andebugulin.nfcguard.testing.grantOverlayPermission
import com.andebugulin.nfcguard.testing.installApp
import com.andebugulin.nfcguard.testing.openWindow
import com.andebugulin.nfcguard.testing.resetAppStateRepository
import com.andebugulin.nfcguard.testing.setDetectorState
import com.andebugulin.nfcguard.testing.setDeviceClock
import com.andebugulin.nfcguard.testing.windowEvent
import com.andebugulin.nfcguard.ui.MainActivity
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.shadows.ShadowToast
import org.robolectric.shadows.ShadowUsageStatsManager
import org.robolectric.shadows.ShadowWindowManagerImpl
import org.robolectric.util.ReflectionHelpers

/**
 * One check of the monitoring loop: find the apps in view, decide, enforce.
 *
 * The plan for a set of windows is `WindowPlanner`'s (covered in `:domain`) and
 * each enforcer is covered on its own. What only lives here is the wiring
 * between them, and in particular:
 *
 *  - **How to look is chosen per check** from `ForegroundDetectorService`.
 *    Overlay and accessibility race badly together — on Samsung the overlay's
 *    appearance kills the accessibility service — so exactly one must act.
 *  - **When nothing is blocked, *both* enforcers' `onAllowed` fire.** Whichever
 *    is not in charge this time may still have state to clean up.
 *
 * The check is driven directly rather than through the loop, which would
 * make these tests timing-dependent for no gain.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalCoroutinesApi::class)
class BlockerServiceTickTest {

    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val usm: UsageStatsManager
        get() = app.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager

    private var controller: ServiceController<BlockerService>? = null
    private var accessibility: ServiceController<ForegroundDetectorService>? = null

    private val blocked = "com.example.social"
    private val launcher = "com.example.launcher"

    @Before fun setUp() {
        ShadowToast.reset()
        // Otherwise every frame of the breeze moves the clock, however short the wait.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(15))
        resetAppStateRepository()
        grantOverlayPermission()
        shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        accessibility = connectAccessibilityService()
        shadowOf(app.packageManager).run {
            val home = ComponentName(launcher, "$launcher.Home")
            addActivityIfNotPresent(home)
            addIntentFilterForActivity(home, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_HOME) })
        }
        screen(interactive = true, locked = false)
    }

    @After fun tearDown() {
        controller?.destroy()
        ReflectionHelpers.setStaticField(BlockerService::class.java, "ownScreenUntil", 0L)
        disconnectAccessibility()
    }

    private fun disconnectAccessibility() {
        accessibility?.destroy()
        accessibility = null
        setDetectorState("isRunning", false)
    }

    private fun screen(interactive: Boolean, locked: Boolean) {
        shadowOf(app.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .setIsInteractive(interactive)
        shadowOf(app.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager)
            .setKeyguardLocked(locked)
    }

    /** Accessibility bound, with these apps filling the screen from top to bottom. */
    private fun windowsOf(vararg apps: String) {
        val service = requireNotNull(accessibility).get()
        val height = 480 / apps.size
        shadowOf(service).setWindows(apps.mapIndexed { i, pkg ->
            service.onAccessibilityEvent(windowEvent(pkg.hashCode(), pkg))
            openWindow(pkg.hashCode(), Rect(0, i * height, 320, (i + 1) * height), layer = i, focused = i == 0)
        })
    }

    /** No accessibility, so only usage events can tell. The previous app pauses. */
    private fun usageEventsReport(vararg apps: String) {
        disconnectAccessibility()
        usageEvents(*apps)
    }

    /** Accessibility is bound, but Android gives it no windows and no token for a card. */
    private fun noWindowListBut(vararg apps: String) {
        disconnectAccessibility()
        setDetectorState("isRunning", true)
        usageEvents(*apps)
    }

    private val resumed = mutableSetOf<String>()
    private var eventTime = System.currentTimeMillis() - 1_000
    private fun usageEvents(vararg apps: String) {
        (resumed - apps.toSet()).forEach { shadowOf(usm).addEvent(it, ++eventTime, UsageEvents.Event.ACTIVITY_PAUSED) }
        (apps.toSet() - resumed).forEach { shadowOf(usm).addEvent(it, ++eventTime, UsageEvents.Event.ACTIVITY_RESUMED) }
        resumed.clear()
        resumed += apps
    }

    private fun command(
        blockedApps: Set<String>,
        blockMode: BlockMode = BlockMode.BLOCK_SELECTED,
        activeModeIds: Set<String> = setOf("m1")
    ) = Intent(app, BlockerService::class.java).apply {
        putStringArrayListExtra("blocked_apps", ArrayList(blockedApps))
        putExtra("block_mode", blockMode.name)
        putStringArrayListExtra("active_mode_ids", ArrayList(activeModeIds))
        putStringArrayListExtra("manually_activated_mode_ids", ArrayList(activeModeIds))
        putExtra("timed_mode_deactivations", HashMap<String, Long>())
        putExtra("mode_names", HashMap(mapOf("m1" to "Deep Work")))
        putExtra("timed_mode_reactivations", HashMap<String, Long>())
    }

    private fun service(
        blockedApps: Set<String> = setOf(blocked),
        blockMode: BlockMode = BlockMode.BLOCK_SELECTED,
        activeModeIds: Set<String> = setOf("m1")
    ): BlockerService {
        val intent = command(blockedApps, blockMode, activeModeIds)
        val controller = Robolectric.buildService(BlockerService::class.java, intent)
            .create().startCommand(0, 0).also { this.controller = it }
        // Only the test drives checks. The loop has already been told to make one.
        val loop = (BlockerService::class.java.getDeclaredField("serviceScope").apply { isAccessible = true }
            .get(controller.get()) as CoroutineScope).coroutineContext.job
        loop.cancelChildren()
        idleMainUntil { loop.children.none() }
        ShadowLooper.idleMainLooper()
        sentHome()
        return controller.get()
    }

    /** The worker's own clock. It moves only when a test says so, however slow the computer is. */
    private val worker = StandardTestDispatcher()

    private fun idleMainUntil(done: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000
        while (!done()) {
            check(System.nanoTime() < deadline) { "the check did not finish" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(1)
        }
    }

    /** Run one check, with the main thread free to read windows and put up covers. */
    private fun tick(service: BlockerService): Long? {
        val check = CoroutineScope(worker).async { service.checkCurrentApp() }
        idleMainUntil {
            worker.scheduler.runCurrent()
            check.isCompleted
        }
        return check.getCompleted()
    }

    /**
     * Run one check while the main thread is stuck, and say how long it took to give up on it.
     * @param meanwhile runs once the check is waiting for that thread.
     */
    private fun tickWithoutMain(service: BlockerService, meanwhile: () -> Unit = {}): Long {
        val began = worker.scheduler.currentTime
        val check = CoroutineScope(worker).async { service.checkCurrentApp() }
        worker.scheduler.runCurrent()
        meanwhile()
        while (!check.isCompleted) {
            check(worker.scheduler.currentTime - began < 10_000) { "the check waits for the main thread" }
            worker.scheduler.advanceTimeBy(10)
            worker.scheduler.runCurrent()
        }
        return worker.scheduler.currentTime - began
    }

    /** A force-close sends HOME; the overlay does not. That is the observable difference. */
    private fun drainStartedActivities(): List<Intent> {
        val out = mutableListOf<Intent>()
        while (true) out += shadowOf(app).nextStartedActivity ?: break
        return out
    }

    private var homesSeen = 0
    private fun sentHome(): Boolean {
        val homes = accessibility?.let { shadowOf(it.get()).globalActionsPerformed.size } ?: 0
        val fresh = homes > homesSeen
        homesSeen = homes
        return drainStartedActivities().any {
            it.action == Intent.ACTION_MAIN && it.categories?.contains(Intent.CATEGORY_HOME) == true
        } || fresh
    }

    private fun coverViews() = accessibility?.let {
        Shadow.extract<ShadowWindowManagerImpl>(it.get().getSystemService(WindowManager::class.java)).views
            .filter { view -> view !is BlockSplashCard }
    }.orEmpty()
    private fun covered() = coverViews().isNotEmpty()

    private fun overlayShowing(service: BlockerService): Boolean {
        val enforcerField = BlockerService::class.java.getDeclaredField("overlayEnforcer")
            .apply { isAccessible = true }
        val enforcer = enforcerField.get(service)
        val showing = OverlayEnforcer::class.java.getDeclaredField("isShowing")
            .apply { isAccessible = true }
        return showing.getBoolean(enforcer)
    }

    // ---------------- which enforcer acts ----------------

    @Test fun `with accessibility bound a blocked app is covered and sent Home`() {
        val service = service()
        windowsOf(blocked)

        tick(service)

        assertTrue(sentHome())
        assertTrue(covered())
        assertFalse("an ordinary overlay can interfere with accessibility", overlayShowing(service))
    }

    @Test fun `without accessibility a blocked app gets the overlay instead`() {
        val service = service()
        usageEventsReport(blocked)

        assertEquals(200L, tick(service))

        assertFalse("the overlay path must not send HOME - that is the force-close enforcer", sentHome())
        assertTrue(overlayShowing(service))
        assertEquals(blocked, BlockerService.recentBlock.value)

        usageEvents(launcher)
        tick(service)
        assertFalse(overlayShowing(service))
    }

    @Test fun `accessibility connecting takes over from the overlay`() {
        val service = service()
        usageEventsReport(blocked)
        tick(service)
        assertTrue(overlayShowing(service))
        accessibility = connectAccessibilityService()
        windowsOf(blocked)
        tick(service)
        assertFalse(overlayShowing(service))
        assertTrue(covered())
    }

    @Test fun `a window event wakes the running monitor without waiting for a poll`() {
        controller = Robolectric.buildService(BlockerService::class.java, command(setOf(blocked))).create().startCommand(0, 0)
        fun waitUntil(what: String, done: () -> Boolean) {
            val deadline = System.nanoTime() + 2_000_000_000
            while (!done()) {
                check(System.nanoTime() < deadline) { "Timed out waiting until $what" }
                ShadowLooper.idleMainLooper()
                Thread.sleep(1)
            }
        }
        windowsOf(launcher)
        waitUntil("the rule is confirmed") { BlockerService.enforcement.value != null }
        windowsOf(blocked)
        requireNotNull(accessibility).get().onAccessibilityEvent(
            AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOWS_CHANGED))
        waitUntil("the app is covered") { covered() }
        assertTrue(sentHome())
    }

    // ---------------- sharing the screen ----------------

    @Test fun `split screen keeps the allowed half and counts one attempt`() {
        val service = service()
        windowsOf(blocked, "com.example.notes")
        repeat(3) {
            assertEquals(5_000L, tick(service))
            ShadowSystemClock.advanceBy(Duration.ofSeconds(6))
        }
        assertFalse(sentHome())
        assertTrue(covered())
        assertEquals(blocked, BlockerService.recentBlock.value)
        assertEquals(setOf("m1"), BlockerService.enforcement.value?.modes)
        assertEquals("one visit, however long it stays in view", 1, attempts())
        for (away in listOf(1L, 6L)) {
            windowsOf(launcher)
            tick(service)
            ShadowSystemClock.advanceBy(Duration.ofSeconds(away))
            windowsOf(blocked)
            tick(service)
        }
        assertEquals("only the later return is a new attempt", 2, attempts())
    }

    private fun attempts() = com.andebugulin.nfcguard.data.StatsRepository.getInstance(app).log.value.days.values
        .sumOf { it.attemptCount }

    @Test fun `a clock change restarts the service command without a gap in the cover`() {
        val hour = 60 * 60_000L
        setDeviceClock(ahead = 3 * hour)
        val repository = AppStateRepository.getInstance(app)
        runBlocking {
            repository.update {
                it.copy(modes = listOf(Mode("m1", "Deep Work", listOf(blocked))), activeModes = setOf("m1"),
                    manuallyActivatedModes = setOf("m1"),
                    timedModeDeactivations = mapOf("m1" to System.currentTimeMillis() + 4 * hour))
            }
        }
        val service = service()
        windowsOf("com.example.notes", blocked)
        tick(service)
        val cover = coverViews().single()
        shadowOf(app).clearStartedServices()

        setDeviceClock()
        BootReceiver().onReceive(app, Intent(Intent.ACTION_TIME_CHANGED))
        assertEquals("Android has not delivered the command yet", listOf(cover), coverViews())
        tick(service)
        assertEquals(listOf(cover), coverViews())

        val restart = requireNotNull(shadowOf(app).nextStartedService) { "the deadline did not move" }
        service.onStartCommand(restart, 0, 2)
        assertEquals("before the next check", listOf(cover), coverViews())
        tick(service)
        assertEquals(listOf(cover), coverViews())
        assertEquals(setOf("m1"), BlockerService.enforcement.value?.modes)

        windowsOf(blocked)
        tick(service)
        assertTrue("a window that opens meanwhile", sentHome())
    }

    @Test fun `without accessibility a shared screen is sent Home rather than hidden`() {
        val service = service()
        usageEventsReport("com.example.notes", blocked)
        tick(service)
        assertTrue(sentHome())
        assertFalse("the overlay would hide the allowed app too", overlayShowing(service))

        fun homeAgain(): Boolean {
            ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
            tick(service)
            return sentHome()
        }
        assertTrue("they still share it", homeAgain())
        usageEvents("com.android.phone", blocked)
        assertFalse("HOME would close a call", homeAgain())
        usageEvents("com.example.notes", blocked)
        val audio = app.getSystemService(AudioManager::class.java)
        audio.mode = AudioManager.MODE_IN_CALL
        assertFalse(homeAgain())
        audio.mode = AudioManager.MODE_NORMAL
        assertTrue(homeAgain())
    }

    @Test fun `the phone app is usable next to a blocked one and under an allow list`() {
        val dialer = "com.example.dialer"
        shadowOf(app.getSystemService(TelecomManager::class.java)).setDefaultDialerPackage(dialer)
        val service = service(blockedApps = emptySet(), blockMode = BlockMode.ALLOW_SELECTED)
        windowsOf(dialer)
        tick(service)
        assertFalse(sentHome() || covered())
        usageEventsReport(dialer)
        tick(service)
        assertFalse(sentHome() || overlayShowing(service))
    }

    @Test fun `under an allow list the chat head of an installed app is covered`() {
        installApp(blocked)
        shadowOf(app.packageManager).addIntentFilterForActivity(ComponentName(blocked, "$blocked.Main"),
            IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
        val service = service(blockedApps = setOf("com.example.notes"), blockMode = BlockMode.ALLOW_SELECTED)
        windowsOf("com.example.notes")
        val bound = requireNotNull(accessibility).get()
        bound.onAccessibilityEvent(windowEvent(7, blocked))
        shadowOf(bound).setWindows(bound.windows +
            openWindow(7, Rect(280, 100, 320, 140), AccessibilityWindowInfo.TYPE_SYSTEM, layer = 9))
        tick(service)
        assertTrue(covered())
        assertFalse(sentHome())
    }

    /** Android lists no app below a dialog that takes every touch. */
    @Test fun `usage events name the app when the window list has none`() {
        val service = service()
        val bound = requireNotNull(accessibility).get()
        fun dialogOver(inFront: String) {
            usageEvents(inFront)
            bound.onAccessibilityEvent(windowEvent(91, "android"))
            shadowOf(bound).setWindows(listOf(
                openWindow(91, Rect(20, 100, 300, 300), AccessibilityWindowInfo.TYPE_SYSTEM, focused = true)))
            tick(service)
            ShadowSystemClock.advanceBy(Duration.ofMillis(200))
            repeat(2) { tick(service) }
        }
        dialogOver("com.example.notes")
        assertFalse(covered() || sentHome())
        dialogOver(blocked)
        assertTrue(covered() && sentHome())
        assertEquals(blocked, BlockerService.recentBlock.value)
        windowsOf("com.example.notes")
        tick(service)
        assertFalse(covered() || sentHome())

        shadowOf(app.getSystemService(AppOpsManager::class.java)).setMode(
            AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), app.packageName, AppOpsManager.MODE_IGNORED)
        dialogOver(blocked)
        assertFalse(covered() || sentHome())
        assertEquals("without usage access it must not ask without pause", 200L, tick(service))
    }

    // ---------------- a main thread that is stuck ----------------

    private fun homes() = shadowOf(requireNotNull(accessibility).get()).globalActionsPerformed
        .count { it == AccessibilityService.GLOBAL_ACTION_HOME }

    /** Starting our own screen can keep it for seconds. */
    @Test fun `a blocked app goes Home while the main thread is stuck, and only once`() {
        val service = service()
        windowsOf(launcher)
        usageEvents(launcher)
        tick(service)
        val confirmed = requireNotNull(BlockerService.enforcement.value)

        usageEvents(blocked)
        val took = tickWithoutMain(service)
        assertTrue("took $took ms", took < 1_000)
        assertEquals(1, homes())
        usageEvents(launcher)
        repeat(10) {
            tickWithoutMain(service)
            ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        }
        assertEquals(1, homes())
        assertSame("nothing says that the block has ended", confirmed, BlockerService.enforcement.value)

        // Looks that were waiting are out of date: the app is still in the list they would read.
        windowsOf(blocked)
        ShadowLooper.idleMainLooper()
        assertEquals(1, homes())
        assertFalse(covered())
        windowsOf(launcher)
        tick(service)
        assertEquals(1, homes())
        assertEquals("the card can explain it now", blocked, BlockerService.recentBlock.value)
    }

    @Test fun `once the main thread is free it counts the HOME that was already sent`() {
        val service = service()
        usageEvents(blocked)
        tickWithoutMain(service)
        assertEquals(1, homes())
        windowsOf(blocked)
        tick(service)
        assertTrue(covered())
        assertEquals("the app has yet to go", 1, homes())
        // Usage events are ahead of the window list now.
        usageEvents(launcher)
        tickWithoutMain(service)
        tick(service)
        assertEquals("still listed, but on its way out", 1, homes())
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        repeat(2) { tick(service) }
        assertEquals("HOME would close what has come since", 1, homes())
        assertTrue(covered())
    }

    @Test fun `a gentle visit goes on while the main thread is stuck`() {
        val service = confirmedGentleBlock()
        val pause = requireNotNull(BlockerService.beginPause(app, blocked, true))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(10))
        assertTrue(BlockerService.openVisit(app, pause))
        windowsOf(blocked)
        tick(service)
        val before = homes()
        usageEvents(blocked)
        tickWithoutMain(service)
        usageEvents() // One screen of the app makes way for another.
        tickWithoutMain(service)
        usageEvents(blocked)
        tickWithoutMain(service)
        assertEquals(before, homes())
    }

    @Test fun `without the main thread nothing is sent Home on a guess`() {
        val service = service()
        fun homesWith(vararg apps: String): Int {
            usageEvents(*apps)
            tickWithoutMain(service)
            return homes()
        }
        assertEquals(0, homesWith("com.example.notes"))
        assertNull("nobody has looked yet", BlockerService.enforcement.value)
        assertEquals("HOME would close the allowed app too", 0, homesWith(blocked, "com.example.notes"))
        assertEquals(0, homesWith(launcher))
        shadowOf(usm).addUsageStats(UsageStatsManager.INTERVAL_DAILY, ShadowUsageStatsManager.UsageStatsBuilder.newBuilder()
            .setPackageName(blocked).setLastTimeStamp(eventTime).setLastTimeUsed(eventTime).build())
        assertEquals("the app was used last, but nothing is in front", 0, homesWith())
        screen(interactive = true, locked = true)
        assertEquals(0, homesWith(blocked))
        screen(interactive = true, locked = false)
        for ((interactive, locked) in listOf(true to true, false to false)) {
            tickWithoutMain(service) { screen(interactive, locked) }
            assertEquals("HOME would close the emergency dialer", 0, homes())
            screen(interactive = true, locked = false)
        }
        // Focus ends, and the service hears of it only on the main thread.
        BlockerService.stop(app)
        assertEquals(0, homesWith(blocked))
    }

    @Test fun `while our own screen starts, checks do not wait for window events`() {
        val service = service()
        windowsOf(launcher)
        assertEquals(5_000L, tick(service))
        var woken = 0
        val before = ForegroundDetectorService.onWindowsChanged
        ForegroundDetectorService.onWindowsChanged = { woken++ }
        Robolectric.buildActivity(MainActivity::class.java).create().destroy()
        ForegroundDetectorService.onWindowsChanged = before
        assertTrue(woken > 0)
        assertEquals(200L, tick(service))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        assertEquals(5_000L, tick(service))
    }

    // ---------------- a phone that rings ----------------

    /** The call pop-up takes a moment to open, and the cover would lie above it. */
    @Test fun `the cover goes as soon as the phone rings and comes back around the call pop-up`() {
        val service = service()
        val audio = app.getSystemService(AudioManager::class.java)
        windowsOf(blocked, "com.example.notes")
        tick(service)
        assertTrue(covered())

        audio.mode = AudioManager.MODE_RINGTONE
        ShadowLooper.idleMainLooper()
        assertFalse("at once, before the next check", covered())
        assertTrue(requireNotNull(tick(service)) in 1..300L)
        assertFalse("the list has no pop-up yet", covered())

        val windows = requireNotNull(accessibility).get().windows
        val popup = Rect(8, 8, 312, 100)
        shadowOf(requireNotNull(accessibility).get())
            .setWindows(windows + openWindow(500, popup, AccessibilityWindowInfo.TYPE_SYSTEM))
        tick(service)
        assertTrue(covered())
        assertTrue(coverViews().none {
            val at = it.layoutParams as WindowManager.LayoutParams
            Rect.intersects(popup, Rect(at.x, at.y, at.x + at.width, at.y + at.height))
        })
        assertFalse(sentHome())
    }

    @Test fun `a phone that rings without a pop-up holds the cover off for a moment only`() {
        val service = service()
        val audio = app.getSystemService(AudioManager::class.java)
        windowsOf(blocked, "com.example.notes")
        audio.mode = AudioManager.MODE_RINGTONE
        ShadowLooper.idleMainLooper()
        tick(service)
        assertFalse(covered())
        ShadowSystemClock.advanceBy(Duration.ofMillis(300))
        tick(service)
        assertTrue(covered())
        for (mode in listOf(AudioManager.MODE_IN_COMMUNICATION, AudioManager.MODE_NORMAL)) {
            audio.mode = mode
            ShadowLooper.idleMainLooper()
            assertTrue("a blocked app can call too", covered())
        }
        audio.mode = AudioManager.MODE_IN_CALL
        ShadowLooper.idleMainLooper()
        assertFalse("only the phone can set this one", covered())
        ShadowSystemClock.advanceBy(Duration.ofMillis(300))
        tick(service)
        assertTrue(covered())

        controller?.destroy()
        controller = null
        requireNotNull(ForegroundDetectorService.windows).enforce(
            BlockDecider.Rule(BlockMode.BLOCK_SELECTED, setOf(blocked)), PhonePackages.Found(setOf(launcher), setOf(app.packageName)),
            locked = false, inFront = null, visiting = { null }, reason = { null }
        )
        audio.mode = AudioManager.MODE_RINGTONE
        ShadowLooper.idleMainLooper()
        assertTrue("nobody listens once focus is over", covered())
    }

    // ---------------- the lock screen ----------------

    @Test fun `a listed app over the lock screen is covered but not confirmed`() {
        val service = service()
        windowsOf(blocked)
        screen(interactive = true, locked = true)
        assertEquals(5_000L, tick(service))
        assertTrue(covered())
        assertFalse(sentHome())
        assertEquals(null, BlockerService.enforcement.value)
        assertEquals(null, BlockerService.recentBlock.value)
        shadowOf(app).registeredReceivers.last { it.intentFilter.hasAction(Intent.ACTION_USER_PRESENT) }
            .broadcastReceiver.onReceive(app, Intent(Intent.ACTION_SCREEN_OFF))
        assertFalse(covered())
    }

    @Test fun `an allow list leaves the lock screen alone`() {
        val service = service(blockedApps = setOf("com.example.notes"), blockMode = BlockMode.ALLOW_SELECTED)
        windowsOf("com.example.alarm")
        screen(interactive = true, locked = true)
        tick(service)
        assertFalse(covered() || sentHome())
    }

    @Test fun `ending focus takes the cover down before the next check`() {
        val service = service()
        windowsOf(blocked)
        tick(service)
        assertTrue(covered())
        service.onStartCommand(Intent().putStringArrayListExtra("active_mode_ids", arrayListOf()), 0, 1)
        assertFalse(covered())
    }

    // ---------------- feedback, confirmation and visits ----------------

    @Test fun `one confirmed HOME gives one private fallback when no window token is available`() {
        val service = service()
        noWindowListBut(blocked)
        tick(service)
        tick(service)
        ShadowLooper.idleMainLooper()
        assertEquals("the app is still there", 0, ShadowToast.shownToastCount())
        repeat(2) {
            noWindowListBut(launcher)
            tick(service)
            ShadowLooper.idleMainLooper()
        }
        assertEquals(1, ShadowToast.shownToastCount())
        assertEquals("App blocked. Open Touch Grass to see why.", ShadowToast.getTextOfLatestToast())
    }

    /** Building the card keeps the main thread busy, and the cover has to come down first. */
    @Test fun `the card waits until the blocked app has gone`() {
        val service = service()
        fun card() = Shadow.extract<ShadowWindowManagerImpl>(
            requireNotNull(accessibility).get().getSystemService(WindowManager::class.java)
        ).views.filterIsInstance<BlockSplashCard>().singleOrNull()
        fun see(vararg apps: String) {
            windowsOf(*apps)
            tick(service)
            // Long enough for the frame that other work on the main thread waits for.
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
        }
        see(blocked)
        assertTrue(covered())
        assertNull(card())
        // On Android 14 the list has no app at all for up to 400 ms before the home screen appears in it.
        shadowOf(requireNotNull(accessibility).get()).setWindows(listOf(
            openWindow(90, Rect(0, 0, 320, 20), AccessibilityWindowInfo.TYPE_SYSTEM)))
        tick(service)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
        assertNull("the blocked app may still be there", card())
        see(launcher)
        assertFalse(covered())
        val first = card()
        assertNotNull(first)
        see(blocked)
        see(launcher)
        assertSame("the same card is still up", first, card())
        see("com.example.notes")
        assertNull("an allowed app is open", card())

        see(blocked)
        see("com.example.notes")
        assertNull("the person went on to an allowed app", card())
        see(launcher)
        assertNull(card())

        see(blocked)
        screen(interactive = false, locked = true)
        tick(service)
        screen(interactive = true, locked = false)
        see(launcher)
        assertNull("the screen was locked in between", card())

        see(blocked)
        service.onStartCommand(command(setOf("com.example.other")), 0, 1)
        see(launcher)
        assertNull("the rule no longer blocks it", card())
    }

    @Test fun `locking takes the card down`() {
        val service = service()
        noWindowListBut(blocked)
        tick(service)
        noWindowListBut(launcher)
        tick(service)
        ShadowLooper.idleMainLooper()
        assertEquals(1, ShadowToast.shownToastCount())
        assertFalse(shadowOf(ShadowToast.getLatestToast()).isCancelled)
        screen(interactive = false, locked = true)
        tick(service)
        ShadowLooper.idleMainLooper()
        assertTrue(shadowOf(ShadowToast.getLatestToast()).isCancelled)
    }

    @Test fun `a gentle block directs the user to the optional visit without granting one`() {
        val service = confirmedGentleBlock(::noWindowListBut)
        noWindowListBut(launcher)
        tick(service)
        ShadowLooper.idleMainLooper()
        assertEquals("App paused. Open Touch Grass for a short visit.", ShadowToast.getTextOfLatestToast())
        assertEquals(blocked, BlockerService.recentBlock.value)
        tick(service)
        ShadowLooper.idleMainLooper()
        assertEquals(1, ShadowToast.shownToastCount())
    }

    @Test fun `an unknown foreground cannot confirm the block and checks continue`() {
        val service = service()
        windowsOf(blocked)
        tick(service)
        assertEquals(blocked, BlockerService.recentBlock.value)
        assertEquals(setOf("m1"), BlockerService.enforcement.value?.modes)

        disconnectAccessibility()
        assertEquals(200L, tick(service))
        assertEquals(null, BlockerService.enforcement.value)
    }

    @Test fun `a second request for the same rule needs a fresh service check`() {
        val service = service()
        windowsOf(app.packageName)
        tick(service)
        assertEquals(setOf("m1"), BlockerService.enforcement.value?.modes)
        BlockerService.start(app, setOf(blocked), BlockMode.BLOCK_SELECTED, setOf("m1"))
        assertEquals(null, BlockerService.enforcement.value)
        tick(service) // The worker can still hold the previous intent.
        assertEquals(null, BlockerService.enforcement.value)
        service.onStartCommand(shadowOf(app).nextStartedService, 0, 1)
        tick(service)
        assertEquals(setOf("m1"), BlockerService.enforcement.value?.modes)
        assertFalse(BlockerService.idle.value)
        val wait = Intent(app, BlockerService::class.java)
            .putStringArrayListExtra("active_mode_ids", arrayListOf())
        service.onStartCommand(wait, 0, 2)
        assertTrue(BlockerService.idle.value)
        assertEquals(null, BlockerService.enforcement.value)
    }

    @Test fun `the blocked package remains available on return but clears on lock`() {
        val service = service()
        windowsOf(blocked)
        tick(service)
        assertEquals(blocked, BlockerService.recentBlock.value)
        windowsOf(app.packageName)
        tick(service)
        assertEquals(blocked, BlockerService.recentBlock.value)
        screen(interactive = false, locked = true)
        tick(service)
        assertEquals(null, BlockerService.recentBlock.value)
    }

    private fun confirmedGentleBlock(show: (Array<String>) -> Unit = ::windowsOf): BlockerService {
        runBlocking {
            AppStateRepository.getInstance(app).update {
                it.copy(modes = listOf(Mode(
                    "m1", "Deep Work", listOf(blocked), gentle = true
                )), activeModes = setOf("m1"))
            }
        }
        val service = service()
        show(arrayOf(blocked))
        tick(service)
        return service
    }

    @Test fun `gentle visit needs the same confirmed app and expires when the screen locks`() {
        val service = confirmedGentleBlock()
        assertEquals(null, BlockerService.beginPause(app, "another", true))
        val pause = requireNotNull(BlockerService.beginPause(app, blocked, true))
        assertFalse(BlockerService.openVisit(app, pause))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(10))
        assertTrue(BlockerService.openVisit(app, pause))
        sentHome()
        windowsOf(blocked)
        tick(service)
        assertFalse(sentHome())
        assertEquals(null, BlockerService.recentBlock.value)
        assertEquals(setOf("m1"), BlockerService.enforcement.value?.modes)
        screen(interactive = false, locked = true)
        tick(service)
        screen(interactive = true, locked = false)
        windowsOf(blocked)
        tick(service)
        assertTrue(sentHome())
    }

    @Test fun `visible countdown offers one choice and never opens automatically`() {
        val service = confirmedGentleBlock()
        val host = Robolectric.buildActivity(android.app.Activity::class.java).setup()
        try {
            val action = GentlePauseView(host.get(), fromOverlay = true)
            action.bind(blocked)
            host.get().setContentView(action)
            val buttons = action.descendants.filterIsInstance<android.widget.Button>()
            val button = buttons.single { it.text == "Pause for 10 seconds" }
            val stay = buttons.single { it.text == "Stay focused" }
            val looper = shadowOf(android.os.Looper.getMainLooper())
            // Deliver the initial layout before clicking. A detached View queues
            // postDelayed callbacks until it is first attached to the window.
            looper.idleFor(Duration.ofMillis(50))
            assertTrue(button.isAttachedToWindow)
            buttons.single { it.text == "1 min" }.performClick()
            val before = android.os.SystemClock.elapsedRealtime()
            button.performClick()
            assertFalse(button.isEnabled)
            looper.idleFor(Duration.ofSeconds(9))
            assertFalse(button.isEnabled)
            looper.idleFor(Duration.ofSeconds(1))
            assertTrue("After ${android.os.SystemClock.elapsedRealtime() - before} ms: ${button.text}", button.isEnabled)
            assertTrue(stay.isShown)
            assertEquals(app.getString(com.andebugulin.nfcguard.R.string.gentle_visit_open, 1), button.text.toString())
            assertEquals(blocked, BlockerService.recentBlock.value)
            windowsOf(blocked)
            button.performClick()
            sentHome()
            tick(service)
            assertFalse(sentHome())
            assertEquals(null, BlockerService.recentBlock.value)
        } finally {
            host.pause().stop().destroy()
        }
    }

    @Test fun `staying focused on the overlay cancels the timer and requests Home`() {
        confirmedGentleBlock()
        val panel = BlockerPanel(app)
        panel.showReason(BlockReason(blocked, false, listOf(BlockReason.Cause("Study")), gentle = true))
        val buttons = panel.descendants.filterIsInstance<android.widget.Button>()
        drainStartedActivities()
        val start = buttons.single { it.text == "Pause for 10 seconds" }
        start.performClick()
        assertFalse(start.isEnabled)
        buttons.single { it.text == "Stay focused" }.performClick()
        assertTrue(start.isEnabled)
        assertTrue(sentHome())
        assertEquals(blocked, BlockerService.recentBlock.value)
    }

    @Test fun `staying focused cancels the recent card without admitting the app`() {
        val service = confirmedGentleBlock()
        val view = GentlePauseView(app)
        view.bind(blocked)
        val buttons = view.descendants.filterIsInstance<android.widget.Button>()
        val start = buttons.single { it.text == "Pause for 10 seconds" }
        start.performClick()
        assertFalse(start.isEnabled)
        buttons.single { it.text == "Stay focused" }.performClick()
        assertTrue(start.isEnabled)
        assertEquals(null, BlockerService.recentBlock.value)
        shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofSeconds(11))
        assertEquals("Pause for 10 seconds", start.text.toString())
        windowsOf(blocked)
        tick(service)
        assertTrue(sentHome())
    }

    @Test fun `leaving closes a gentle visit and sharing the screen does not`() {
        val service = confirmedGentleBlock()
        val pause = requireNotNull(BlockerService.beginPause(app, blocked, true))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(10))
        assertTrue(BlockerService.openVisit(app, pause))
        sentHome()
        windowsOf(blocked, "example.other")
        tick(service)
        windowsOf("example.other", blocked)
        assertEquals(5_000L, tick(service))
        assertFalse(sentHome() || covered())
        ShadowSystemClock.advanceBy(Duration.ofSeconds(297))
        assertEquals("the visit ends before the next safety check", 3_000L, tick(service))
        windowsOf("example.other")
        tick(service)
        windowsOf(blocked)
        tick(service)
        assertTrue(sentHome())
    }

    @Test fun `a fresh command cancels a gentle pause even for the same rule`() {
        val service = confirmedGentleBlock()
        val pause = requireNotNull(BlockerService.beginPause(app, blocked, true))
        service.onStartCommand(Intent(), 0, 2)
        assertEquals(null, BlockerService.remainingPause(pause))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(10))
        assertFalse(BlockerService.openVisit(app, pause))
    }

    @Test fun `a new service request invalidates the visit before Android handles the command`() {
        confirmedGentleBlock()
        val pause = requireNotNull(BlockerService.beginPause(app, blocked, true))
        BlockerService.start(app, setOf(blocked), BlockMode.BLOCK_SELECTED, setOf("m1"))
        assertEquals(null, BlockerService.remainingPause(pause))
    }

    @Test fun `unlaunchable accessibility return never leaves an app pass behind`() {
        val service = confirmedGentleBlock()
        windowsOf(app.packageName)
        tick(service)
        val pause = requireNotNull(BlockerService.beginPause(app, blocked, false))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(10))
        assertFalse(BlockerService.openVisit(app, pause))
        drainStartedActivities()
        windowsOf(blocked)
        tick(service)
        assertTrue(sentHome())
    }

    @Test fun `a rule change keeps the explanation only while this app remains blocked`() {
        val service = service()
        windowsOf(blocked)
        tick(service)
        windowsOf(app.packageName)
        tick(service)
        fun setApps(vararg apps: String) {
            service.onStartCommand(Intent().putStringArrayListExtra("blocked_apps", arrayListOf(*apps)), 0, 1)
        }
        setApps(blocked, "example.other")
        assertEquals(blocked, BlockerService.recentBlock.value)
        setApps("example.other")
        assertEquals(null, BlockerService.recentBlock.value)
        setApps(blocked)
        assertEquals(null, BlockerService.recentBlock.value)
    }

    // ---------------- the allow path ----------------

    @Test fun `an app that is not blocked is left alone`() {
        val service = service()
        windowsOf("com.example.notes")

        tick(service)

        assertFalse(sentHome())
        assertFalse(overlayShowing(service))
    }

    @Test fun `the launcher is never blocked`() {
        val service = service(blockedApps = setOf(blocked, launcher))
        windowsOf(launcher)
        tick(service)
        assertFalse(sentHome() || covered())
        usageEventsReport(launcher)
        tick(service)
        assertFalse(sentHome() || overlayShowing(service))
    }

    @Test fun `a critical system app is never blocked even when blocklisted`() {
        val critical = BlockDecider.CRITICAL_SYSTEM_APPS.first()
        val service = service(blockedApps = setOf(critical))
        windowsOf(critical)

        tick(service)

        assertFalse("blocking Settings would trap the user", sentHome())
        assertFalse(overlayShowing(service))
    }

    @Test fun `reopening a blocked app at once is met with Home at once`() {
        val service = service()
        repeat(5) {
            windowsOf(blocked)
            tick(service)
            assertTrue(sentHome())
            windowsOf(launcher)
            tick(service)
            assertFalse(covered())
        }
    }

    @Test fun `Home is not repeated while the last one is at work`() {
        val service = service()
        windowsOf(blocked)
        usageEvents(blocked)
        assertEquals(1_000L, tick(service))
        assertTrue(sentHome())

        tick(service)
        assertFalse(sentHome())
        assertTrue(covered())

        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        assertEquals("usage events have to confirm it", 0L, tick(service))
        assertFalse(sentHome())
        tick(service)
        assertTrue("the first one did not work", sentHome())
    }

    /** Android 17 opened the emergency dialer after HOME, and then our second HOME closed it: the list was 500 ms behind. */
    @Test fun `no second HOME closes the emergency dialer that was opened after the first`() {
        val service = service()
        val bound = requireNotNull(accessibility).get()
        for (reported in listOf(false, true)) {
            windowsOf(blocked)
            usageEvents(blocked)
            tick(service)
            assertTrue(sentHome())
            ShadowSystemClock.advanceBy(Duration.ofMillis(300))
            usageEvents()
            ShadowSystemClock.advanceBy(Duration.ofMillis(200))
            usageEvents("com.android.phone")
            if (reported) bound.onAccessibilityEvent(windowEvent(900, "com.android.phone"))
            repeat(30) {
                tick(service)
                assertFalse("reported: $reported, round $it", sentHome())
                ShadowSystemClock.advanceBy(Duration.ofMillis(100))
            }
            windowsOf(launcher)
            tick(service)
        }
    }

    @Test fun `a window list that is missing for a moment does not bring a second HOME`() {
        val service = service()
        val bound = requireNotNull(accessibility).get()
        shadowOf(usm).addUsageStats(UsageStatsManager.INTERVAL_DAILY, ShadowUsageStatsManager.UsageStatsBuilder.newBuilder()
            .setPackageName(blocked).setLastTimeStamp(eventTime).setLastTimeUsed(eventTime).build())
        windowsOf(blocked)
        usageEvents(blocked)
        tick(service)
        assertTrue(sentHome())
        shadowOf(bound).setWindows(emptyList())
        usageEvents()
        repeat(15) {
            ShadowSystemClock.advanceBy(Duration.ofMillis(100))
            tick(service)
            assertFalse("it was used last, but it has left", sentHome())
        }

        bound.onAccessibilityEvent(windowEvent(901, launcher))
        usageEvents(launcher)
        tick(service)
        usageEvents(blocked)
        tick(service)
        assertTrue("opened again", sentHome())
        windowsOf(blocked)
        tick(service)
        assertTrue(covered())
        assertFalse("the list is back and knows of it", sentHome())
    }

    // ---------------- gates before any of that ----------------

    @Test fun `nothing is enforced while the screen is off`() {
        val service = service()
        windowsOf(blocked)
        screen(interactive = false, locked = false)

        assertEquals("screen-off must suspend periodic checks", null, tick(service))

        assertFalse(sentHome())
        assertFalse(overlayShowing(service))
    }

    @Test fun `nothing is enforced behind the keyguard`() {
        val service = service()
        usageEventsReport(blocked)
        screen(interactive = true, locked = true)

        assertEquals("while awake keep a fallback for missed unlock events", 500L, tick(service))

        assertFalse(sentHome())
    }

    /**
     * With nothing active and nothing blocked there is no decision to make, and
     * the tick returns before detection — which is what stops a stale blocklist
     * being evaluated during a mode transition.
     */
    @Test fun `with no active modes and an empty blocklist it enforces nothing`() {
        val service = service(blockedApps = emptySet(), activeModeIds = emptySet())
        windowsOf(blocked)

        assertEquals("waiting for a schedule must suspend periodic checks", null, tick(service))

        assertFalse(sentHome())
        assertFalse(overlayShowing(service))
    }

    @Test fun `an allowlist mode blocks anything outside the list`() {
        val service = service(
            blockedApps = setOf("com.example.notes"),
            blockMode = BlockMode.ALLOW_SELECTED
        )
        windowsOf(blocked)

        tick(service)

        assertTrue("under ALLOW_SELECTED an unlisted app is blocked", sentHome())
    }

    @Test fun `an allowlist mode leaves a listed app alone`() {
        val service = service(
            blockedApps = setOf("com.example.notes"),
            blockMode = BlockMode.ALLOW_SELECTED
        )
        windowsOf("com.example.notes")

        tick(service)

        assertFalse(sentHome())
    }
}
