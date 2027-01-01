package com.andebugulin.nfcguard.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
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
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.telecom.TelecomManager
import android.util.SparseArray
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.view.descendants
import androidx.test.core.app.ApplicationProvider
import com.andebugulin.nfcguard.BlockDecider
import com.andebugulin.nfcguard.BlockMode
import com.andebugulin.nfcguard.Mode
import com.andebugulin.nfcguard.data.AppLogger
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
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAccessibilityService
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowProcess
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.shadows.ShadowToast
import org.robolectric.shadows.ShadowUsageStatsManager
import org.robolectric.shadows.ShadowWindowManagerImpl
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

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
        soundStarts()
    }

    /** Behind its cover, only an app whose sound was not there before is sent Home. */
    private fun soundStarts() {
        windowsOf(launcher)
        requireNotNull(ForegroundDetectorService.windows).enforce(BlockDecider.Rule(BlockMode.BLOCK_SELECTED, emptySet()),
            PhonePackages.Found(setOf(launcher), emptySet(), emptySet(), emptySet()), locked = false, inFront = null,
            visiting = { null }, reason = { null })
        windowsOf()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        videoStarts()
    }

    private fun silence() = shadowOf(app.getSystemService(AudioManager::class.java)).run {
        setIsMusicActive(false)
        setActivePlaybackConfigurationsFor(emptyList(), /* notifyCallbackListeners = */ true)
    }

    private fun videoStarts() = shadowOf(app.getSystemService(AudioManager::class.java)).run {
        setIsMusicActive(true)
        val video = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
        for (playing in listOf(emptyList(), listOf(video))) setActivePlaybackConfigurationsFor(playing, /* notifyCallbackListeners = */ true)
    }

    @After fun tearDown() {
        watcher?.quit()
        controller?.destroy()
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
        val height = 480 / apps.size.coerceAtLeast(1)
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
        // Long enough ago to count as quiet, but never so long that the detector has read past it on a slow machine.
        eventTime = maxOf(eventTime, System.currentTimeMillis() - 1_500)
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

    /** Open [name] and check until HOME has had its second of quiet. */
    private fun openUntilHome(service: BlockerService, name: String = blocked) {
        sentHome()
        windowsOf(name)
        usageEvents(name)
        tick(service)
        assertTrue(covered())
        assertFalse("the cover comes at once, HOME does not", sentHome())
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        repeat(2) { tick(service) }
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
            .filter { view -> view !is BlockSplashCard && (view.layoutParams as WindowManager.LayoutParams).alpha > 0f }
    }.orEmpty()
    private fun covered() = coverViews().isNotEmpty()
    private fun card() = Shadow.extract<ShadowWindowManagerImpl>(
        requireNotNull(accessibility).get().getSystemService(WindowManager::class.java)
    ).views.filterIsInstance<BlockSplashCard>().singleOrNull()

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

        openUntilHome(service)

        assertTrue(sentHome())
        assertTrue(covered())
        assertFalse("an ordinary overlay can interfere with accessibility", overlayShowing(service))
    }

    /** Android answers a crashed process only once its dialog is closed, up to 5 minutes later. Our cover lies over it. */
    @Config(sdk = [26, 29, 34])
    @Test fun `a crash ends the process before Android shows its dialog below the cover`() {
        val own = Thread.getDefaultUncaughtExceptionHandler()
        var dialogs = 0
        Thread.setDefaultUncaughtExceptionHandler { _, _ -> dialogs++ }
        fun killedByCrash(onMain: Boolean): Boolean {
            ShadowProcess.clearKilledProcesses()
            val crash = IllegalStateException("crash")
            if (onMain) Thread.currentThread().run { uncaughtExceptionHandler?.uncaughtException(this, crash) }
            else Thread { throw crash }.run { start(); join() }
            return ShadowProcess.wasKilled(Process.myPid())
        }
        try {
            windowsOf(blocked)
            tick(service())
            assertTrue(covered())
            assertTrue(killedByCrash(onMain = true))
            assertTrue(killedByCrash(onMain = false))
            assertEquals(0, dialogs)

            controller?.destroy()
            controller = null
            assertFalse(covered())
            assertFalse("with nothing in the way Android hears of it", killedByCrash(onMain = false))
            assertEquals(1, dialogs)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(own)
        }
    }

    @Implements(AccessibilityService::class)
    class BreaksDown : ShadowAccessibilityService() {
        @Implementation(minSdk = 30) public override fun getWindowsOnAllDisplays(): SparseArray<List<AccessibilityWindowInfo>> =
            if (broken) error("broken") else super.getWindowsOnAllDisplays()

        companion object { var broken = false }
    }

    /** Nobody knows what fails on a phone that we have never seen. */
    @Config(sdk = [34], shadows = [BreaksDown::class])
    @Test fun `when a check fails no cover stays up, and the checks go on`() {
        BreaksDown.broken = false
        AppLogger.clear()
        windowsOf(blocked)
        controller = Robolectric.buildService(BlockerService::class.java, command(setOf(blocked))).create().startCommand(0, 0)
        idleMainUntil { covered() && BlockerService.enforcement.value != null }

        BreaksDown.broken = true
        fun event() = requireNotNull(accessibility).get().onAccessibilityEvent(windowEvent(blocked.hashCode(), blocked))
        event()
        idleMainUntil { !covered() && BlockerService.enforcement.value == null }
        assertTrue(AppLogger.getLogText().contains("Monitoring error: IllegalStateException"))

        BreaksDown.broken = false
        event()
        idleMainUntil { covered() && BlockerService.enforcement.value != null }
    }

    // ---------------- a main thread that hangs ----------------

    /** The thread that asks. After a jump of the clock each of its timers is due once, as on a phone. */
    private var watcher: HandlerThread? = null
    private fun watcherLooper() = shadowOf(requireNotNull(watcher).looper)

    private fun watchMain(service: BlockerService) {
        ShadowProcess.clearKilledProcesses()
        val thread = HandlerThread("watcher").apply { start() }.also { watcher = it }
        watcherLooper().pause()
        CoroutineScope(Handler(thread.looper).asCoroutineDispatcher()).launch { service.endWhenStuck() }
        watcherLooper().idle()
    }

    private fun pass(ms: Long, mainRuns: Boolean) = repeat((ms / 100).toInt()) {
        ShadowSystemClock.advanceBy(Duration.ofMillis(100))
        if (mainRuns) ShadowLooper.idleMainLooper()
        watcherLooper().idle()
    }

    /** The main thread hangs for [ms]. Returns when our process ended, if it did. */
    private fun hang(ms: Long): Long? {
        ShadowProcess.clearKilledProcesses()
        return (100L..ms step 100).firstOrNull {
            pass(100, mainRuns = false)
            ShadowProcess.wasKilled(Process.myPid())
        }
    }

    private fun coverUp() = service().also {
        windowsOf(blocked)
        tick(it)
        assertTrue(covered())
        watchMain(it)
        pass(1_000, mainRuns = true)
    }

    @Config(sdk = [26, 29, 34])
    @Test fun `a main thread that hangs below a cover ends the process within 8 seconds`() {
        coverUp()
        // It can hang at any moment between two questions.
        for (later in 0L..3_000L step 300) {
            pass(3_000 + later, mainRuns = true)
            val end = requireNotNull(hang(8_000)) { "after $later ms" }
            assertTrue("$end ms after $later ms", end > 4_500)
        }
        val logged = ShadowLog.getLogsForTag("BLOCKER_SERVICE").last().throwable
        assertTrue("where it hangs", logged.stackTrace.any { it.className == javaClass.name })
    }

    @Test fun `a main thread that is busy for four and a half seconds is left alone`() {
        coverUp()
        for (later in 0L..3_000L step 300) {
            pass(3_000 + later, mainRuns = true)
            assertNull("after $later ms", hang(4_500))
        }
        pass(3_000, mainRuns = true)
        assertFalse(ShadowProcess.wasKilled(Process.myPid()))
    }

    @Test fun `without a cover nobody asks whether the main thread hangs`() {
        windowsOf(launcher)
        val service = service()
        tick(service)
        watchMain(service)
        pass(1_000, mainRuns = true)
        assertNull(hang(30_000))
        assertEquals("nothing wakes the phone", Duration.ZERO, watcherLooper().nextScheduledTaskTime)
    }

    @Test fun `nobody asks any more once the cover has gone`() {
        val service = coverUp()
        pass(4_000, mainRuns = true)
        windowsOf(launcher)
        tick(service)
        assertFalse(covered())
        pass(100, mainRuns = true)
        assertNull(hang(30_000))
        assertEquals("nothing wakes the phone", Duration.ZERO, watcherLooper().nextScheduledTaskTime)
    }

    @Test fun `a cover still counts while the main thread hangs in taking it down`() {
        coverUp()
        requireNotNull(ForegroundDetectorService.windows).clear()
        assertNotNull(hang(8_000))
    }

    /** The clock goes on meanwhile. Afterwards the thread that asks can run first, and Android can freeze us again at once. */
    @Test fun `a process that Android froze is not taken for one that hangs`() {
        coverUp()
        for (later in 100L..2_600L step 100) {
            pass(later, mainRuns = true)
            repeat(3) {
                ShadowSystemClock.advanceBy(Duration.ofMinutes(10))
                watcherLooper().idle()
            }
        }
        pass(3_000, mainRuns = true)
        assertFalse(ShadowProcess.wasKilled(Process.myPid()))
    }

    @Test fun `the overlay without accessibility counts as a cover`() {
        val service = service()
        usageEventsReport(blocked)
        tick(service)
        assertTrue(overlayShowing(service))
        watchMain(service)
        pass(1_000, mainRuns = true)
        assertNotNull(hang(8_000))
    }

    @Test fun `the card after HOME counts as a cover`() {
        val service = service()
        val card = requireNotNull(ForegroundDetectorService.blockSplash)
        assertTrue(card.show(gentle = false))
        watchMain(service)
        pass(1_000, mainRuns = true)
        assertNotNull(hang(8_000))

        card.dismiss()
        pass(1_000, mainRuns = true)
        assertNull(hang(30_000))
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

        openUntilHome(service)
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
        assertTrue(covered() && !sentHome())
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        tick(service)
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

    /** As for a moment after accessibility connects. */
    @Test fun `with no window list HOME waits for a quiet second and the end of a call`() {
        val service = service()
        val audio = app.getSystemService(AudioManager::class.java)
        noWindowListBut(blocked)
        audio.mode = AudioManager.MODE_IN_CALL
        tick(service)
        assertFalse(sentHome() || overlayShowing(service))
        assertNull(BlockerService.enforcement.value)
        audio.mode = AudioManager.MODE_NORMAL
        tick(service)
        assertTrue(sentHome())

        usageEvents(launcher)
        tick(service)
        eventTime = System.currentTimeMillis() - 100
        usageEvents(blocked)
        tick(service)
        assertFalse("another app may be opening", sentHome())
    }

    /** Android tells a service which rights it was bound with. */
    @Implements(AccessibilityService::class)
    class BoundWith : ShadowAccessibilityService() {
        @Implementation fun getServiceInfo() = AccessibilityServiceInfo().also {
            ReflectionHelpers.callInstanceMethod<Unit>(it, "setCapabilities", ClassParameter.from(Int::class.java, rights))
        }

        companion object { var rights = 0 }
    }

    /** As on Android 8 to 10 after an update from a version that did not ask for the window list. */
    @Config(sdk = [26, 29, 34], shadows = [BoundWith::class])
    @Test fun `without the right to the window list HOME goes at once`() {
        for ((rights, waits) in listOf(AccessibilityServiceInfo.CAPABILITY_CAN_RETRIEVE_WINDOW_CONTENT to true, 0 to false)) {
            BoundWith.rights = rights
            disconnectAccessibility()
            accessibility = connectAccessibilityService()
            val service = service()
            homesSeen = 0
            fun opens(app: String) {
                eventTime = System.currentTimeMillis() - 100
                usageEvents(app)
                tick(service)
            }
            opens(launcher)
            opens(blocked)
            assertEquals(!waits, sentHome())
            assertFalse("both at once race", overlayShowing(service))
            if (!waits) assertEquals(blocked, BlockerService.recentBlock.value)

            ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
            opens(launcher)
            val audio = app.getSystemService(AudioManager::class.java)
            audio.mode = AudioManager.MODE_IN_CALL
            opens(blocked)
            assertFalse("HOME could close the call", sentHome())
            audio.mode = AudioManager.MODE_NORMAL
            tick(service)
            if (!waits) assertTrue(sentHome())
            ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
            opens(launcher)
        }
    }

    // ---------------- a main thread that is stuck ----------------

    /** HOME from another thread closed the app that had opened in the meantime. */
    @Test fun `a check that waits for the main thread acts on what is in front by then`() {
        val service = service()
        val homes = { shadowOf(requireNotNull(accessibility).get()).globalActionsPerformed.size }
        windowsOf(blocked)
        usageEvents(blocked)
        val check = CoroutineScope(worker).async { service.checkCurrentApp() }
        worker.scheduler.advanceTimeBy(5_000)
        assertFalse(check.isCompleted)
        assertEquals(0, homes())
        windowsOf("com.example.notes")
        usageEvents("com.example.notes")
        while (!check.isCompleted) {
            ShadowLooper.idleMainLooper()
            worker.scheduler.advanceUntilIdle()
        }
        assertEquals(0, homes())
        assertFalse(covered())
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

    /** An app that rings there by itself does not always tell Android, so nothing else would show that it is a call. */
    @Test fun `nothing is covered or confirmed over the lock screen, whatever kind of list it is`() {
        fun lockedBehaviour(service: BlockerService) {
            windowsOf(blocked)
            tick(service)
            assertTrue(covered())
            screen(interactive = true, locked = true)
            assertEquals("the phone can be unlocked without an event", 5_000L, tick(service))
            assertFalse("the cover that stood goes too", covered())
            assertFalse(sentHome())
            assertEquals(null, BlockerService.enforcement.value)
            assertEquals(null, BlockerService.recentBlock.value)
            screen(interactive = true, locked = false)
            tick(service)
            assertTrue("unlocked", covered())
            shadowOf(app).registeredReceivers.last { it.intentFilter.hasAction(Intent.ACTION_USER_PRESENT) }
                .broadcastReceiver.onReceive(app, Intent(Intent.ACTION_SCREEN_OFF))
            assertFalse("the screen is off", covered())
        }
        lockedBehaviour(service())
        controller?.destroy()
        lockedBehaviour(service(blockedApps = setOf("com.example.notes"), blockMode = BlockMode.ALLOW_SELECTED))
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
        fun see(vararg apps: String) {
            windowsOf(*apps)
            tick(service)
            // Long enough for the frame that other work on the main thread waits for.
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
        }
        fun block() {
            openUntilHome(service)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
        }
        block()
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
        block()
        see(launcher)
        assertSame("the same card is still up", first, card())
        see("com.example.notes")
        assertNull("an allowed app is open", card())

        block()
        see("com.example.notes")
        assertNull("the person went on to an allowed app", card())
        see(launcher)
        assertNull(card())

        block()
        screen(interactive = false, locked = true)
        tick(service)
        screen(interactive = true, locked = false)
        see(launcher)
        assertNull("the screen was locked in between", card())

        block()
        service.onStartCommand(command(setOf("com.example.other")), 0, 1)
        see(launcher)
        assertNull("the rule no longer blocks it", card())
    }

    /** It lies where a call pops up, and would hide the button that answers it. */
    @Test @Config(sdk = [28, 34]) fun `the card goes for a call and does not come up over one`() {
        val service = service()
        val audio = app.getSystemService(AudioManager::class.java)
        fun see(vararg apps: String) {
            if (apps.isNotEmpty()) windowsOf(*apps)
            tick(service)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
        }
        val calls = mapOf<String, () -> Unit>(
            "it rings" to { audio.mode = AudioManager.MODE_RINGTONE },
            "a dialled call is opening, and the list does not have it yet" to {
                requireNotNull(accessibility).get().onAccessibilityEvent(windowEvent(500, "com.android.phone"))
            },
            "a call is on" to { audio.mode = AudioManager.MODE_IN_COMMUNICATION }
        )
        for ((what, call) in calls) {
            fun block() {
                videoStarts()
                openUntilHome(service)
                assertTrue(what, sentHome())
            }
            fun over() {
                audio.mode = AudioManager.MODE_NORMAL
                ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
                see()
            }
            block()
            see(launcher)
            assertNotNull(what, card())
            call()
            see()
            assertNull(what, card())
            over()

            block()
            call()
            see(launcher)
            assertNull("$what before it comes", card())
            over()
            assertNull("$what, and is over", card())
        }
    }

    @Test fun `no card follows when the person has had five seconds to read the cover`() {
        silence()
        val service = service()
        fun homeAfter(ms: Long): Boolean {
            ShadowSystemClock.advanceBy(Duration.ofMillis(ms))
            repeat(2) { tick(service) }
            return sentHome()
        }
        windowsOf(blocked)
        usageEvents(blocked)
        tick(service)
        assertFalse(homeAfter(1_000) || homeAfter(3_900))
        assertTrue(homeAfter(100))
        windowsOf(launcher)
        tick(service)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
        assertFalse(covered())
        assertNull(card())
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

    @Config(shadows = [WindowEnforcerTest.RefusingWindows::class])
    @Test fun `a refused cover cannot confirm the block and checks continue`() {
        val service = service()
        windowsOf(blocked)
        tick(service)
        assertTrue("without a cover HOME goes at once", sentHome())
        assertEquals(blocked, BlockerService.recentBlock.value)
        assertEquals(setOf("m1"), BlockerService.enforcement.value?.modes)

        app.getSystemService(AudioManager::class.java).mode = AudioManager.MODE_IN_CALL
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        tick(service)
        // Nothing is meant to be covered until the call has had its time to open.
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        assertNotNull(tick(service))
        assertFalse("HOME would close the call", sentHome())
        assertNull(BlockerService.enforcement.value)
        assertNull(BlockerService.recentBlock.value)
    }

    @Config(shadows = [WindowEnforcerTest.RefusingWindows::class])
    @Test fun `a refused overlay cannot confirm the block and checks continue`() {
        val service = service()
        usageEventsReport("com.example.notes", blocked)
        tick(service)
        assertTrue(sentHome())
        assertEquals(blocked, BlockerService.recentBlock.value)
        assertEquals(setOf("m1"), BlockerService.enforcement.value?.modes)

        usageEvents(blocked)
        assertEquals(200L, tick(service))
        assertNull(BlockerService.enforcement.value)
        assertNull(BlockerService.recentBlock.value)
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
        openUntilHome(service)
        assertTrue(sentHome())
    }

    /** HOME would take the cover away, and the visit with it. */
    @Test fun `a blocked app is not sent Home while its cover counts down to a visit`() {
        silence()
        usageEvents(blocked)
        val service = confirmedGentleBlock()
        val pause = requireNotNull(BlockerService.beginPause(app, blocked, true))
        fun waitUntil(ms: Long) {
            val rest = requireNotNull(BlockerService.remainingPause(pause)) - (GentleVisits.PAUSE_MS - ms)
            ShadowSystemClock.advanceBy(Duration.ofMillis(rest))
            repeat(2) { tick(service) }
            assertFalse("after $ms ms", sentHome())
            assertTrue(covered())
        }
        for (ms in listOf(1_000L, 5_000L, 9_900L, 10_000L)) waitUntil(ms)
        assertTrue(BlockerService.openVisit(app, pause))
        tick(service)
        assertFalse(sentHome() || covered())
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
        openUntilHome(service)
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
        openUntilHome(service)
        assertTrue(sentHome())
    }

    /** Nothing looks in between, so the visit never ends early but can outlast a switch that was this quick. */
    @Test fun `a switch to another app and back between two checks does not end a gentle visit`() {
        val service = confirmedGentleBlock()
        val pause = requireNotNull(BlockerService.beginPause(app, blocked, true))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(10))
        assertTrue(BlockerService.openVisit(app, pause))
        windowsOf(blocked)
        tick(service)
        windowsOf("example.other")
        windowsOf(blocked)
        sentHome()
        tick(service)
        assertFalse(sentHome() || covered())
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
        videoStarts()
        openUntilHome(service)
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

        assertFalse(sentHome() || covered())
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

        assertFalse("blocking Settings would trap the user", sentHome() || covered())
        assertFalse(overlayShowing(service))
    }

    @Test fun `reopening a blocked app at once is met with the cover at once`() {
        val service = service()
        repeat(5) {
            openUntilHome(service)
            assertTrue(sentHome())
            windowsOf(launcher)
            usageEvents(launcher)
            tick(service)
            assertFalse(covered())
        }
    }

    @Test fun `without accessibility a blocked app that is reopened at once gets the overlay at once`() {
        val service = service()
        disconnectAccessibility()
        repeat(5) {
            usageEvents(blocked)
            tick(service)
            assertTrue(overlayShowing(service))
            usageEvents(launcher)
            tick(service)
            assertFalse(overlayShowing(service))
        }
    }

    @Test fun `without accessibility a shared screen that is opened again at once is sent Home again at once`() {
        val service = service()
        disconnectAccessibility()
        repeat(5) {
            usageEvents("com.example.notes", blocked)
            tick(service)
            assertTrue("time ${it + 1}", sentHome())
            usageEvents(launcher)
            tick(service)
        }
    }

    @Test fun `Home is not repeated while the last one is at work`() {
        val service = service()
        usageEvents(blocked)
        openUntilHome(service)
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
            openUntilHome(service)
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
        openUntilHome(service)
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

        openUntilHome(service)

        assertTrue("under ALLOW_SELECTED an unlisted app is blocked", sentHome())
    }

    @Test fun `an allowlist mode leaves a listed app alone`() {
        val service = service(
            blockedApps = setOf("com.example.notes"),
            blockMode = BlockMode.ALLOW_SELECTED
        )
        windowsOf("com.example.notes")

        tick(service)

        assertFalse(sentHome() || covered())
    }
}
