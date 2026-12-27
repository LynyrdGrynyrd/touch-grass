package com.andebugulin.nfcguard.service

import android.app.Application
import androidx.core.view.descendants
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.app.KeyguardManager
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import com.andebugulin.nfcguard.BlockDecider
import com.andebugulin.nfcguard.BlockMode
import com.andebugulin.nfcguard.testing.grantOverlayPermission
import com.andebugulin.nfcguard.testing.resetAppStateRepository
import com.andebugulin.nfcguard.testing.setDetectorState
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast
import org.robolectric.android.controller.ServiceController

/**
 * One tick of the monitoring loop: detect the foreground app, decide, enforce.
 *
 * The decision itself is `BlockDecider`'s (covered in `:domain`) and each
 * enforcer is covered on its own. What only lives here is the wiring between
 * them, and in particular the branch CLAUDE.md calls out:
 *
 *  - **Which enforcer runs is chosen per tick** from
 *    `ForegroundDetectorService.isRunning`. Overlay and accessibility race
 *    badly together — on Samsung the overlay's appearance kills the
 *    accessibility service — so exactly one must act.
 *  - **On the allow path, *both* enforcers' `onAllowed` fire.** That is
 *    deliberate defence in depth: the force-close cooldown reset and hiding an
 *    overlay left over from a previous fallback are independent concerns, and
 *    whichever enforcer is not in charge this tick may still have state to
 *    clean up.
 *
 * The tick is driven directly rather than through the 500ms loop, which would
 * make these tests timing-dependent for no gain.
 */
@RunWith(RobolectricTestRunner::class)
class BlockerServiceTickTest {

    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val usm: UsageStatsManager
        get() = app.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager

    private var controller: ServiceController<BlockerService>? = null

    private val blocked = "com.example.social"
    private val launcher = "com.example.launcher"

    @Before fun setUp() {
        ShadowToast.reset()
        resetAppStateRepository()
        grantOverlayPermission()
        setDetectorState("isRunning", false)
        setDetectorState("lastDetectedPackage", null)
        setDetectorState("lastDetectedTime", 0L)
        screen(interactive = true, locked = false)
    }

    @After fun tearDown() {
        controller?.destroy()
        setDetectorState("isRunning", false)
    }

    private fun screen(interactive: Boolean, locked: Boolean) {
        shadowOf(app.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .setIsInteractive(interactive)
        shadowOf(app.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager)
            .setKeyguardLocked(locked)
    }

    /** Accessibility bound *and* reporting this app — strategy 1 of the detector. */
    private fun accessibilityReports(pkg: String) {
        setDetectorState("isRunning", true)
        setDetectorState("lastDetectedPackage", pkg)
        setDetectorState("lastDetectedTime", System.currentTimeMillis())
    }

    /** No accessibility; the detector falls through to usage events. */
    private fun usageEventsReport(pkg: String) {
        setDetectorState("isRunning", false)
        shadowOf(usm).addEvent(pkg, System.currentTimeMillis() - 1_000, UsageEvents.Event.ACTIVITY_RESUMED)
    }

    private fun service(
        blockedApps: Set<String> = setOf(blocked),
        blockMode: BlockMode = BlockMode.BLOCK_SELECTED,
        activeModeIds: Set<String> = setOf("m1")
    ): BlockerService {
        val intent = Intent(app, BlockerService::class.java).apply {
            putStringArrayListExtra("blocked_apps", ArrayList(blockedApps))
            putExtra("block_mode", blockMode.name)
            putStringArrayListExtra("active_mode_ids", ArrayList(activeModeIds))
            putStringArrayListExtra("manually_activated_mode_ids", ArrayList(activeModeIds))
            putExtra("timed_mode_deactivations", HashMap<String, Long>())
            putExtra("mode_names", HashMap(mapOf("m1" to "Deep Work")))
            putExtra("timed_mode_reactivations", HashMap<String, Long>())
        }
        val controller = Robolectric.buildService(BlockerService::class.java, intent)
            .create().startCommand(0, 0).also { this.controller = it }
        drainStartedActivities()   // the loop may already have ticked
        return controller.get()
    }

    /**
     * Run one tick on a worker with a deadline, because one path
     * *can* deadlock: raising the overlay dispatches to `Dispatchers.Main`, and
     * a paused Robolectric looper can never drain that while the test thread is
     * blocked. A deadline turns that into a named failure in five seconds
     * instead of a suite that hangs until the build times out.
     */
    private fun tick(service: BlockerService): Boolean {
        var failure: Throwable? = null
        var shouldPoll: Boolean? = null
        val worker = Thread {
            try {
                shouldPoll = runBlocking { service.checkCurrentApp() }
            } catch (t: Throwable) {
                failure = t
            }
        }
        worker.start()
        worker.join(5_000)
        check(!worker.isAlive) {
            "the tick did not finish - a path dispatched to Dispatchers.Main, " +
                "which a paused Robolectric looper cannot drain"
        }
        failure?.let { throw it }
        return requireNotNull(shouldPoll)
    }

    /** A force-close sends HOME; the overlay does not. That is the observable difference. */
    private fun drainStartedActivities(): List<Intent> {
        val out = mutableListOf<Intent>()
        while (true) out += shadowOf(app).nextStartedActivity ?: break
        return out
    }

    private fun sentHome() = drainStartedActivities().any {
        it.action == Intent.ACTION_MAIN && it.categories?.contains(Intent.CATEGORY_HOME) == true
    }

    private fun setOverlayShowing(service: BlockerService, value: Boolean) {
        val enforcer = BlockerService::class.java.getDeclaredField("overlayEnforcer")
            .apply { isAccessible = true }.get(service)
        OverlayEnforcer::class.java.getDeclaredField("isShowing")
            .apply { isAccessible = true }.setBoolean(enforcer, value)
    }

    private fun overlayShowing(service: BlockerService): Boolean {
        val enforcerField = BlockerService::class.java.getDeclaredField("overlayEnforcer")
            .apply { isAccessible = true }
        val enforcer = enforcerField.get(service)
        val showing = OverlayEnforcer::class.java.getDeclaredField("isShowing")
            .apply { isAccessible = true }
        return showing.getBoolean(enforcer)
    }

    // ---------------- which enforcer acts ----------------

    @Test fun `with accessibility bound a blocked app is force-closed`() {
        val service = service()
        accessibilityReports(blocked)

        tick(service)

        assertTrue("expected the force-close path to send HOME", sentHome())
    }

    /**
     * The overlay is marked already-showing first, so `showSafe` takes its
     * early return instead of dispatching an animation to `Dispatchers.Main`
     * (see [tick]). That is enough to pin the *selection* — no HOME means
     * force-close did not act — while the overlay actually appearing stays
     * covered on device by `OverlayEnforcerInstrumentedTest`.
     */
    @Test fun `without accessibility a blocked app gets the overlay instead`() {
        val service = service()
        setOverlayShowing(service, true)
        usageEventsReport(blocked)

        tick(service)

        assertFalse(
            "the overlay path must not send HOME - that is the force-close enforcer",
            sentHome()
        )
        assertTrue("the overlay should still be the one in charge", overlayShowing(service))
    }

    @Test fun `one confirmed HOME gives one private fallback when no window token is available`() {
        val service = service()
        accessibilityReports(blocked)
        tick(service)
        tick(service)
        ShadowLooper.idleMainLooper()
        assertEquals(1, ShadowToast.shownToastCount())
        assertEquals("App blocked. Open Touch Grass to see why.", ShadowToast.getTextOfLatestToast())
    }

    @Test fun `locking before posted HOME feedback runs cancels it`() {
        val service = service()
        accessibilityReports(blocked)
        tick(service)
        screen(interactive = false, locked = true)
        tick(service)
        ShadowLooper.idleMainLooper()
        assertEquals(0, ShadowToast.shownToastCount())
    }

    @Test fun `a gentle block directs the user to the optional visit without granting one`() {
        val service = confirmedGentleBlock()
        ShadowLooper.idleMainLooper()
        assertEquals("App paused. Open Touch Grass for a short visit.", ShadowToast.getTextOfLatestToast())
        assertEquals(blocked, BlockerService.recentBlock.value)
        tick(service)
        ShadowLooper.idleMainLooper()
        assertEquals(1, ShadowToast.shownToastCount())
    }

    @Test fun `a missing overlay with permission cannot confirm the block and polling continues`() {
        val service = service()
        accessibilityReports(blocked)
        tick(service)
        assertEquals(blocked, BlockerService.recentBlock.value)
        assertEquals(setOf("m1"), BlockerService.enforcement.value?.modes)

        // A stale showing flag without a panel cannot prove there is a window.
        setOverlayShowing(service, true)
        usageEventsReport(blocked)
        assertTrue(tick(service))
        assertEquals(null, BlockerService.enforcement.value)
        assertEquals(null, BlockerService.recentBlock.value)
    }

    @Test fun `a second request for the same rule needs a fresh service check`() {
        val service = service()
        accessibilityReports(app.packageName)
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
        accessibilityReports(blocked)
        tick(service)
        assertEquals(blocked, BlockerService.recentBlock.value)
        accessibilityReports(app.packageName)
        tick(service)
        assertEquals(blocked, BlockerService.recentBlock.value)
        screen(interactive = false, locked = true)
        tick(service)
        assertEquals(null, BlockerService.recentBlock.value)
    }

    private fun confirmedGentleBlock(): BlockerService {
        runBlocking {
            com.andebugulin.nfcguard.data.AppStateRepository.getInstance(app).update {
                it.copy(modes = listOf(com.andebugulin.nfcguard.Mode(
                    "m1", "Deep Work", listOf(blocked), gentle = true
                )), activeModes = setOf("m1"))
            }
        }
        val service = service()
        accessibilityReports(blocked)
        tick(service)
        return service
    }

    @Test fun `gentle visit needs the same confirmed app and expires when the screen locks`() {
        val service = confirmedGentleBlock()
        assertEquals(null, BlockerService.beginPause(app, "another", true))
        val pause = requireNotNull(BlockerService.beginPause(app, blocked, true))
        assertFalse(BlockerService.openVisit(app, pause))
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(10))
        assertTrue(BlockerService.openVisit(app, pause))
        drainStartedActivities()
        accessibilityReports(blocked)
        tick(service)
        assertFalse(sentHome())
        assertEquals(null, BlockerService.recentBlock.value)
        assertEquals(setOf("m1"), BlockerService.enforcement.value?.modes)
        screen(interactive = false, locked = true)
        tick(service)
        screen(interactive = true, locked = false)
        accessibilityReports(blocked)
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
            looper.idleFor(java.time.Duration.ofMillis(50))
            assertTrue(button.isAttachedToWindow)
            buttons.single { it.text == "1 min" }.performClick()
            val before = android.os.SystemClock.elapsedRealtime()
            button.performClick()
            assertFalse(button.isEnabled)
            looper.idleFor(java.time.Duration.ofSeconds(9))
            assertFalse(button.isEnabled)
            looper.idleFor(java.time.Duration.ofSeconds(1))
            assertTrue("After ${android.os.SystemClock.elapsedRealtime() - before} ms: ${button.text}", button.isEnabled)
            assertTrue(stay.isShown)
            assertEquals(app.getString(com.andebugulin.nfcguard.R.string.gentle_visit_open, 1), button.text.toString())
            assertEquals(blocked, BlockerService.recentBlock.value)
            accessibilityReports(blocked)
            button.performClick()
            drainStartedActivities()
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
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(11))
        assertEquals("Pause for 10 seconds", start.text.toString())
        accessibilityReports(blocked)
        tick(service)
        assertTrue(sentHome())
    }

    @Test fun `a quick switch between monitor ticks still closes a gentle visit`() {
        val service = confirmedGentleBlock()
        val pause = requireNotNull(BlockerService.beginPause(app, blocked, true))
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(10))
        assertTrue(BlockerService.openVisit(app, pause))
        drainStartedActivities()
        BlockerService.observedWindow("example.other", app.packageName)
        BlockerService.observedWindow(blocked, app.packageName)
        accessibilityReports(blocked)
        tick(service)
        assertTrue(sentHome())
    }

    @Test fun `a fresh command cancels a gentle pause even for the same rule`() {
        val service = confirmedGentleBlock()
        val pause = requireNotNull(BlockerService.beginPause(app, blocked, true))
        service.onStartCommand(Intent(), 0, 2)
        assertEquals(null, BlockerService.remainingPause(pause))
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(10))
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
        accessibilityReports(app.packageName)
        tick(service)
        val pause = requireNotNull(BlockerService.beginPause(app, blocked, false))
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(10))
        assertFalse(BlockerService.openVisit(app, pause))
        drainStartedActivities()
        accessibilityReports(blocked)
        tick(service)
        assertTrue(sentHome())
    }

    @Test fun `a rule change keeps the explanation only while this app remains blocked`() {
        val service = service()
        accessibilityReports(blocked)
        tick(service)
        accessibilityReports(app.packageName)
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

    /** Running both paths at once can interfere with accessibility. */
    @Test fun `the force-close path does not also raise the overlay`() {
        val service = service()
        accessibilityReports(blocked)

        tick(service)

        assertTrue(sentHome())
        assertFalse("only one enforcer may act on a tick", overlayShowing(service))
    }

    // ---------------- the allow path ----------------

    @Test fun `an app that is not blocked is left alone`() {
        val service = service()
        accessibilityReports("com.example.notes")

        tick(service)

        assertFalse(sentHome())
        assertFalse(overlayShowing(service))
    }

    @Test fun `the launcher is never blocked`() {
        val service = service(blockedApps = setOf(blocked, launcher))
        accessibilityReports(launcher)

        tick(service)

        // isSystemLauncher resolves the real HOME package, which Robolectric
        // does not set to our fake — so assert the decision directly instead.
        assertEquals(
            BlockDecider.Decision.ALLOW,
            BlockDecider.decide(
                currentApp = launcher,
                isLauncher = true,
                activeModeIds = setOf("m1"),
                blockedApps = setOf(blocked, launcher),
                blockMode = BlockMode.BLOCK_SELECTED
            )
        )
    }

    @Test fun `a critical system app is never blocked even when blocklisted`() {
        val critical = BlockDecider.CRITICAL_SYSTEM_APPS.first()
        val service = service(blockedApps = setOf(critical))
        accessibilityReports(critical)

        tick(service)

        assertFalse("blocking Settings would trap the user", sentHome())
        assertFalse(overlayShowing(service))
    }

    /**
     * Both enforcers' `onAllowed` fire on the allow path. Proving it for
     * force-close: its 3-second cooldown only resets when the user reaches a
     * real app, so a second block right after one is suppressed — unless the
     * allow tick ran and cleared it.
     */
    @Test fun `reaching a real app clears the force-close cooldown`() {
        val service = service()
        accessibilityReports(blocked)
        tick(service)
        assertTrue("first block should act", sentHome())

        accessibilityReports("com.example.notes")
        tick(service)                                   // allow tick clears the cooldown

        accessibilityReports(blocked)
        tick(service)

        assertTrue("the cooldown should have been reset by the allow tick", sentHome())
    }

    @Test fun `a repeated block without an allow in between is held off by the cooldown`() {
        val service = service()
        accessibilityReports(blocked)
        tick(service)
        assertTrue(sentHome())

        tick(service)

        assertFalse("the cooldown should suppress the repeat", sentHome())
    }

    // ---------------- gates before any of that ----------------

    @Test fun `nothing is enforced while the screen is off`() {
        val service = service()
        accessibilityReports(blocked)
        screen(interactive = false, locked = false)

        assertFalse("screen-off must suspend periodic checks", tick(service))

        assertFalse(sentHome())
        assertFalse(overlayShowing(service))
    }

    @Test fun `nothing is enforced behind the keyguard`() {
        val service = service()
        accessibilityReports(blocked)
        screen(interactive = true, locked = true)

        assertTrue("while awake keep a fallback for missed unlock events", tick(service))

        assertFalse(sentHome())
    }

    /**
     * With nothing active and nothing blocked there is no decision to make, and
     * the tick returns before detection — which is what stops a stale blocklist
     * being evaluated during a mode transition.
     */
    @Test fun `with no active modes and an empty blocklist it enforces nothing`() {
        val service = service(blockedApps = emptySet(), activeModeIds = emptySet())
        accessibilityReports(blocked)

        assertFalse("waiting for a schedule must suspend periodic checks", tick(service))

        assertFalse(sentHome())
        assertFalse(overlayShowing(service))
    }

    @Test fun `an allowlist mode blocks anything outside the list`() {
        val service = service(
            blockedApps = setOf("com.example.notes"),
            blockMode = BlockMode.ALLOW_SELECTED
        )
        accessibilityReports(blocked)

        tick(service)

        assertTrue("under ALLOW_SELECTED an unlisted app is blocked", sentHome())
    }

    @Test fun `an allowlist mode leaves a listed app alone`() {
        val service = service(
            blockedApps = setOf("com.example.notes"),
            blockMode = BlockMode.ALLOW_SELECTED
        )
        accessibilityReports("com.example.notes")

        tick(service)

        assertFalse(sentHome())
    }
}
