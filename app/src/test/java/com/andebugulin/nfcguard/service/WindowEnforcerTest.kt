package com.andebugulin.nfcguard.service

import android.accessibilityservice.AccessibilityService
import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.Region
import android.hardware.HardwareBuffer
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Looper
import android.os.Process
import android.os.Build
import android.os.SystemClock
import android.view.SurfaceControl
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.AnimationUtils
import android.view.animation.Transformation
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.test.core.app.ApplicationProvider
import com.andebugulin.nfcguard.BlockDecider
import com.andebugulin.nfcguard.BlockMode
import com.andebugulin.nfcguard.Box
import com.andebugulin.nfcguard.WindowPlan
import com.andebugulin.nfcguard.testing.connectAccessibilityService
import com.andebugulin.nfcguard.testing.grantOverlayPermission
import com.andebugulin.nfcguard.testing.openWindow
import com.andebugulin.nfcguard.testing.resetAppStateRepository
import com.andebugulin.nfcguard.testing.windowEvent
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAccessibilityService
import org.robolectric.shadows.ShadowAccessibilityWindowInfo
import org.robolectric.shadows.ShadowNativeBitmap
import org.robolectric.shadows.ShadowSettings
import org.robolectric.shadows.ShadowSurfaceControl
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.shadows.ShadowWindowManagerImpl
import org.robolectric.util.ReflectionHelpers

/** Real accessibility service and view classes over a made-up window list. The plan itself is tested in `:domain`. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w400dp-h800dp-mdpi", sdk = [28, 34])
class WindowEnforcerTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val main = shadowOf(Looper.getMainLooper())
    private val service by lazy { connectAccessibilityService() }
    private val enforcer get() = requireNotNull(ForegroundDetectorService.windows)

    private val screen = Rect(0, 0, 400, 800)
    private val top = Rect(0, 0, 400, 395)
    private val bottom = Rect(0, 405, 400, 800)
    private val social = "example.social"
    private val notes = "example.notes"
    private val home = "example.home"
    private var visiting: String? = null
    private var inView: Set<String>? = null
    private var chosen = emptySet<String>()
    private var dialers = emptySet<String>()
    private var checks = 0

    @Before fun setUp() {
        resetAppStateRepository()
        grantOverlayPermission()
        shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        service.get()
        startOver()
        ForegroundDetectorService.onWindowsChanged = { checks++ }
    }

    @After fun tearDown() {
        ForegroundDetectorService.onWindowsChanged = null
        service.destroy()
    }

    private fun opened(id: Int, app: String) = service.get().onAccessibilityEvent(windowEvent(id, app))

    private fun look(
        vararg windows: AccessibilityWindowInfo,
        rule: BlockDecider.Rule = BlockDecider.Rule(BlockMode.BLOCK_SELECTED, setOf(social)),
        locked: Boolean = false,
        inFront: List<String>? = null
    ): WindowEnforcer.Look? {
        shadowOf(service.get()).setWindows(windows.toList())
        return enforcer.enforce(rule, PhonePackages.Found(setOf(home), setOf(app.packageName), dialers, chosen), locked, inFront,
            visiting = { inView = it; visiting }, reason = { null })
    }

    /** These windows, looked at whenever the enforcer asks for it, until HOME has had its second of quiet. */
    private fun quiet(
        vararg windows: AccessibilityWindowInfo, inFront: List<String> = listOf(social),
        rule: BlockDecider.Rule = BlockDecider.Rule(BlockMode.BLOCK_SELECTED, setOf(social))
    ): WindowEnforcer.Look {
        val first = requireNotNull(look(*windows, rule = rule))
        ShadowSystemClock.advanceBy(Duration.ofMillis(1_000))
        val due = requireNotNull(look(*windows, rule = rule))
        assertFalse("never without asking what has opened", first.sentHome || due.sentHome)
        return requireNotNull(look(*windows, rule = rule, inFront = inFront.takeIf { due.askUsage }))
    }

    private fun views(): List<View> = Shadow.extract<ShadowWindowManagerImpl>(
        service.get().getSystemService(WindowManager::class.java)).views.toList()

    private fun View.window() = layoutParams as WindowManager.LayoutParams
    private fun View.animations() = window().windowAnimations
    private fun covers() = views().filter { it.window().alpha > 0f }

    /** Covers that wait out of sight. They never take a touch, and bring neither words nor a fade with them. */
    private fun waiting() = views().filter { it.window().alpha == 0f }.onEach {
        val out = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        assertEquals(out, it.window().flags and out)
        assertEquals(0, it.animations())
        assertTrue(it.panels().isEmpty())
    }

    private fun View.bounds() = (layoutParams as WindowManager.LayoutParams).let { Rect(it.x, it.y, it.x + it.width, it.y + it.height) }

    /** The players that make sound, by the numbers Android gives them. */
    private fun playing(vararg players: Int, usage: Int = AudioAttributes.USAGE_MEDIA) {
        val audio = app.getSystemService(AudioManager::class.java)
        val attributes = AudioAttributes.Builder().setUsage(usage).build()
        shadowOf(audio).setIsMusicActive(players.isNotEmpty())
        shadowOf(audio).setActivePlaybackConfigurationsFor(players.map { attributes })
        audio.activePlaybackConfigurations.zip(players.toList()).forEach { (player, number) ->
            ReflectionHelpers.setField(player, "mPlayerIId", number)
        }
        listeners().forEach { it.onPlaybackConfigChanged(audio.activePlaybackConfigurations) }
    }

    /** Who hears from Android when a player starts or stops. */
    private fun listeners() = ReflectionHelpers.getField<Set<AudioManager.AudioPlaybackCallback>>(
        shadowOf(app.getSystemService(AudioManager::class.java)), "audioPlaybackCallbacks").toList()

    /** Focus starts on the home screen with [music], and [next] is what a second later makes sound. */
    private fun startOver(music: IntArray = intArrayOf(), next: () -> Unit = { playing(1) }) {
        enforcer.clear()
        ShadowSystemClock.advanceBy(Duration.ofMillis(1_000))
        playing(*music)
        opened(99, home)
        look(openWindow(99, screen))
        ShadowSystemClock.advanceBy(Duration.ofMillis(1_000))
        next()
    }

    private fun homes() = shadowOf(service.get()).globalActionsPerformed
        .count { it == AccessibilityService.GLOBAL_ACTION_HOME }

    /** Whether Android counts one of our own screens as the one in front, from the moment it is started. */
    private fun ownScreen(inFront: Boolean) = shadowOf(app.getSystemService(ActivityManager::class.java)).setProcesses(
        listOf(ActivityManager.RunningAppProcessInfo(app.packageName, Process.myPid(), emptyArray()).apply {
            importance = if (inFront || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
                else ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
            if (!inFront) importanceReasonCode = ActivityManager.RunningAppProcessInfo.REASON_SERVICE_IN_USE
        }))

    /** Lets the main thread finish, and returns every window of ours that was up meanwhile. */
    private fun upMeanwhile() = buildSet {
        while (!main.isIdle) {
            main.runOneTask()
            addAll(views())
        }
    }

    /** The first window of a process takes a slow phone most of a second, and a blocked app would be open meanwhile. */
    @Test @Config(sdk = [26, 28, 34]) fun `once focus is on the first window is made before an app needs it, and goes at once`() {
        ownScreen(inFront = false)
        look(openWindow(99, screen))
        assertTrue("this look does not wait for it", views().isEmpty())
        val window = upMeanwhile().single()
        assertEquals(Rect(0, 0, 1, 1), window.bounds())
        assertEquals("nobody sees it", 0f, window.window().alpha)
        val apart = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        assertEquals("nor does it take a touch or the focus", apart, window.window().flags and apart)
        assertEquals("nor do screen readers hear of it", View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS,
            window.importantForAccessibility)
        assertTrue(views().isEmpty() && !window.isAttachedToWindow)
        repeat(3) {
            look(openWindow(99, screen))
            assertTrue("only once", upMeanwhile().isEmpty())
        }
    }

    @Test fun `the first window is not made ahead while it could be in the way`() {
        val audio = app.getSystemService(AudioManager::class.java)
        opened(1, social)
        opened(2, notes)
        opened(91, "android")
        fun look(why: String, vararg windows: AccessibilityWindowInfo, locked: Boolean = false, made: Int = 0) {
            look(*windows, locked = locked)
            assertEquals(why, made, upMeanwhile().size)
        }
        val allowed = openWindow(2, screen, focused = true)
        ownScreen(inFront = true)
        look("our own screen opens", allowed)
        ownScreen(inFront = false)
        look("the lock screen", allowed, locked = true)
        audio.mode = AudioManager.MODE_IN_CALL
        look("a call", allowed)
        audio.mode = AudioManager.MODE_NORMAL
        opened(20, "com.android.phone")
        look("a call may be opening", allowed)
        ShadowSystemClock.advanceBy(Duration.ofMillis(500))
        look("something may be below the dialog", system(91, dialog, focused = true))
        // It comes between the look and its turn.
        look(allowed)
        enforcer.callStarts()
        assertTrue("a ring", upMeanwhile().isEmpty())
        ShadowSystemClock.advanceBy(Duration.ofMillis(300))
        look("nothing is in the way", allowed, made = 1)
    }

    @Test fun `after a cover the first window is not made again`() {
        opened(1, social)
        look(openWindow(1, screen))
        assertEquals(1, covers().size)
        ownScreen(inFront = false)
        look(openWindow(99, screen))
        assertTrue(upMeanwhile().isEmpty())
    }

    @Test fun `without a window list the caller has to look elsewhere`() {
        assertNull(look())
    }

    @Test fun `a blocked app is covered, then sent Home, and the cover waits until it has gone`() {
        opened(1, social)
        val first = requireNotNull(look(openWindow(1, screen)))
        assertEquals(listOf(social), first.blocked)
        assertTrue(first.applied)
        assertEquals(1_000L, first.nextLook)
        assertEquals(screen, covers().single().bounds())
        val cover = covers().single()
        assertEquals(1_000L, quiet(openWindow(1, screen)).nextLook)
        assertEquals(1, homes())

        // HOME is still at work. Nothing is repeated and the same window stays up.
        ShadowSystemClock.advanceBy(Duration.ofMillis(200))
        val second = requireNotNull(look(openWindow(1, screen)))
        assertFalse(second.sentHome)
        assertEquals(800L, second.nextLook)
        assertEquals(1, homes())
        assertSame(cover, covers().single())

        opened(2, home)
        val gone = requireNotNull(look(openWindow(2, screen)))
        assertTrue(gone.blocked.isEmpty() && !gone.otherApp)
        assertTrue(covers().isEmpty())
    }

    /** Our own screen can take seconds to start, and a cover left up meanwhile hides the home screen. */
    @Test fun `a cover goes at once, even if the main thread is busy next`() {
        opened(1, social)
        opened(2, home)
        look(openWindow(1, screen))
        main.idle()
        val cover = covers().single()
        assertTrue(cover.isAttachedToWindow)
        look(openWindow(2, screen))
        assertFalse(cover.isAttachedToWindow)
    }

    /**
     * A process has one render thread for all its windows. On a busy phone it takes seconds to start, and
     * a main thread that waits for it can't cover anything. Our screens need it, covers and cards don't.
     */
    @Test fun `only our screens are drawn by the render thread`() {
        opened(1, social)
        look(openWindow(1, screen))
        val flags = (covers().single().layoutParams as WindowManager.LayoutParams).flags
        assertEquals(0, flags and WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)
        val screens = requireNotNull(app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_ACTIVITIES).activities)
            .filter { it.name.startsWith("com.andebugulin") }
        assertTrue(screens.isNotEmpty())
        for (screen in screens) assertTrue(screen.name, screen.flags and ActivityInfo.FLAG_HARDWARE_ACCELERATED != 0)
    }

    /** After our HOME, Android drops the window from its list first, and then slides it down for 225 ms. */
    @Test fun `the full cover fades only after the app has slid away`() {
        opened(1, social)
        quiet(openWindow(1, screen))
        assertEquals(1, homes())
        val style = covers().single().animations()
        val attributes = app.obtainStyledAttributes(style, intArrayOf(android.R.attr.windowExitAnimation))
        val exit = AnimationUtils.loadAnimation(app, attributes.getResourceId(0, 0))
        attributes.recycle()
        fun alpha(at: Long) = Transformation().also { exit.getTransformation(at, it) }.alpha
        exit.startTime = 0
        assertEquals(1f, alpha(0))
        assertEquals(1f, alpha(225))
        assertEquals(0f, alpha(350))
    }

    /** Then a call or an allowed app can come next, and the wait for the slide would hide it. */
    @Test fun `the cover of an app that leaves without our HOME does not wait for anything`() {
        opened(1, social)
        opened(2, home)
        for (again in listOf("first", "after an earlier HOME")) {
            look(openWindow(1, screen))
            assertEquals(again, 0, covers().single().animations())
            quiet(openWindow(1, screen))
            look(openWindow(2, screen))
        }
    }

    @Test fun `reopening at once is met with the cover at once and with its own second of quiet`() {
        opened(1, social)
        opened(2, home)
        repeat(5) {
            look(openWindow(1, screen))
            assertEquals(screen, covers().single().bounds())
            ShadowSystemClock.advanceBy(Duration.ofMillis(900))
            look(openWindow(2, screen))
            assertTrue(covers().isEmpty())
        }
        assertEquals(0, homes())
        assertTrue(quiet(openWindow(1, screen)).sentHome)
    }

    /** HOME works a moment later and closes whatever is in front by then. */
    @Test fun `HOME waits until nothing but the blocked app has moved for a second`() {
        opened(1, social)
        opened(4, "com.android.systemui")
        val blocked = openWindow(1, screen, focused = true)
        val ours = openWindow(70, screen, AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY, layer = 70)
        val headsUp = system(4, Rect(0, 0, 400, 100))
        fun after(millis: Long, vararg windows: AccessibilityWindowInfo): WindowEnforcer.Look {
            ShadowSystemClock.advanceBy(Duration.ofMillis(millis))
            return requireNotNull(look(*windows))
        }
        val disturbances = mapOf<String, () -> Unit>(
            "a pop-up opens over it" to {
                after(0, blocked, openWindow(8, dialog, AccessibilityWindowInfo.TYPE_SYSTEM))
                after(0, blocked)
            },
            "the focus moves" to { after(0, openWindow(1, screen)); after(0, blocked) },
            "its window moves" to { after(0, openWindow(1, top, focused = true)); after(0, blocked) },
            "another app reports a window that is not listed yet" to { opened(7, notes) }
        )
        for ((what, happens) in disturbances) {
            after(0, blocked)
            assertFalse(what, after(900, ours, blocked).askUsage)
            happens()
            val words = after(0, blocked).nextLook
            assertEquals("$what: one look for the words, then one for HOME", 1_000L, words + after(words, blocked).nextLook)
            assertFalse(what, after(999 - words, blocked).askUsage)
            assertTrue(what, after(1, blocked).askUsage)
            startOver()
        }
        fun bar(layer: Int) = openWindow(4, statusBar, AccessibilityWindowInfo.TYPE_SYSTEM, layer = layer)
        for (nothing in listOf({ opened(1, social) }, { opened(70, app.packageName) })) {
            after(0, blocked, bar(layer = 1))
            after(900, blocked, ours, bar(layer = 71))
            nothing()
            assertTrue("our own windows come and go, and the others move up and down", after(100, blocked, bar(layer = 1)).askUsage)
            startOver()
        }

        after(0, blocked)
        repeat(30) { assertFalse("someone may be about to tap it", after(1_000, headsUp, blocked).askUsage) }
        assertEquals(1_000L, after(0, blocked).nextLook)
        assertTrue(quiet(blocked).sentHome)
        assertEquals(1, homes())
    }

    @Test fun `HOME is not sent if another app has opened, a phone rings or a call is on`() {
        opened(1, social)
        val blocked = openWindow(1, screen, focused = true)
        val audio = app.getSystemService(AudioManager::class.java)
        val words = quiet(blocked, inFront = emptyList()).nextLook
        ShadowSystemClock.advanceBy(Duration.ofMillis(words))
        assertFalse("the look for the words asks nothing", requireNotNull(look(blocked)).askUsage)
        ShadowSystemClock.advanceBy(Duration.ofMillis(4_000 - words))
        for (inFront in listOf(emptyList(), listOf(notes), listOf(notes, social))) {
            val seen = quiet(blocked, inFront = inFront)
            assertFalse("$inFront", seen.sentHome || seen.askUsage)
            assertEquals("nothing has changed since", 5_000L, seen.nextLook)
            ShadowSystemClock.advanceBy(Duration.ofMillis(4_000))
        }
        for (mode in listOf(AudioManager.MODE_RINGTONE, AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION)) {
            audio.mode = mode
            assertFalse("$mode", quiet(blocked).sentHome)
            ShadowSystemClock.advanceBy(Duration.ofMillis(4_000))
        }
        audio.mode = AudioManager.MODE_NORMAL
        assertEquals(0, homes())
        assertTrue("an app that crashed never pauses", quiet(blocked, inFront = listOf(social, notes)).sentHome)
    }

    @Test fun `where no cover can lie over the app the first Home goes at once and the second waits`() {
        opened(1, social)
        opened(5, notes)
        // An app floats this over the whole screen, so nothing of ours can cover the app below.
        val windows = arrayOf(openWindow(5, screen, AccessibilityWindowInfo.TYPE_SYSTEM, layer = 20, focused = true), openWindow(1, screen))
        val audio = app.getSystemService(AudioManager::class.java)
        audio.mode = AudioManager.MODE_IN_CALL
        assertFalse(requireNotNull(look(*windows)).sentHome)
        ShadowSystemClock.advanceBy(Duration.ofMillis(1_000))
        assertEquals("there is no cover to write on", 5_000L, requireNotNull(look(*windows)).nextLook)
        startOver()
        audio.mode = AudioManager.MODE_NORMAL
        playing()
        assertTrue("there is no time to wait", requireNotNull(look(*windows)).sentHome)
        ShadowSystemClock.advanceBy(Duration.ofMillis(999))
        look(*windows, inFront = listOf(social))
        assertEquals(1, homes())
        ShadowSystemClock.advanceBy(Duration.ofMillis(1))
        assertTrue(requireNotNull(look(*windows)).askUsage)
        look(*windows, inFront = listOf(social))
        assertEquals(2, homes())

        startOver()
        assertTrue(requireNotNull(look(*windows)).sentHome)
        ShadowSystemClock.advanceBy(Duration.ofMillis(600))
        look(*windows, system(4, Rect(0, 0, 400, 100)))
        look(*windows)
        ShadowSystemClock.advanceBy(Duration.ofMillis(400))
        look(*windows, inFront = listOf(social))
        assertEquals("something has just been on the screen", 3, homes())
    }

    /** Every cover is refused, as when Android has just dropped the accessibility service's token. */
    @Implements(className = "android.view.WindowManagerImpl", isInAndroidSdk = false)
    class RefusingWindows : ShadowWindowManagerImpl() {
        @Implementation override fun addView(view: View, params: ViewGroup.LayoutParams): Unit = throw WindowManager.BadTokenException()
    }

    @Config(shadows = [RefusingWindows::class])
    @Test fun `where Android refuses the cover the first Home goes at once`() {
        opened(1, social)
        val look = requireNotNull(look(openWindow(1, screen, focused = true)))
        assertTrue(look.sentHome && look.applied)
    }

    @Test fun `behind a cover only an app that plays sound is sent Home`() {
        opened(1, social)
        val blocked = openWindow(1, screen, focused = true)
        playing()
        val seen = quiet(blocked)
        assertFalse(seen.sentHome)
        assertTrue(seen.applied)
        repeat(20) {
            ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
            assertFalse("there is nothing to go Home for", requireNotNull(look(blocked)).askUsage)
        }
        assertEquals(0, homes())
        assertEquals(1, covers().size)
        playing(1)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        assertTrue(requireNotNull(look(blocked)).askUsage)
        assertTrue(requireNotNull(look(blocked, inFront = listOf(social))).sentHome)
    }

    /** HOME would not stop music, and it could close the app that is opened next. */
    @Test fun `sound from before the blocked app does not send it Home`() {
        opened(1, social)
        opened(2, home)
        val blocked = openWindow(1, screen, focused = true)
        val homeScreen = openWindow(2, screen, focused = true)
        fun pass(ms: Long) = ShadowSystemClock.advanceBy(Duration.ofMillis(ms))
        fun homeAfter(vararg music: Int, next: () -> Unit): Boolean {
            startOver(music, next)
            val sent = quiet(blocked).sentHome
            assertEquals(screen, covers().single().bounds())
            return sent
        }
        assertFalse("music", homeAfter(1) {})
        assertFalse("another sound ends", homeAfter(1, 2) { playing(1) })
        assertTrue("a video takes over from it", homeAfter(1) { playing(2) })
        assertTrue("a video plays as well", homeAfter(1) { playing(1, 2) })
        assertFalse("a voice tells the way", homeAfter { playing(2, usage = AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE) })
        assertTrue("the list is 450 ms behind", homeAfter {
            playing(2)
            look(homeScreen)
            pass(450)
        })
        assertTrue("the app is opened again while its sound fades", homeAfter {
            playing(2)
            look(blocked)
            pass(300)
            look(homeScreen)
            pass(700)
            playing()
            look(homeScreen)
            playing(2)
        })
        assertFalse("music is started between two visits", homeAfter {
            look(blocked)
            playing(2)
            pass(1_000)
            look(homeScreen)
            pass(1_000)
        })
        assertFalse("music is started long after the last look", homeAfter {
            playing(2)
            pass(3_000)
        })
        assertFalse("music plays as its app is left, and for a moment the list has no app", homeAfter {
            playing(2)
            pass(3_000)
            look(homeScreen)
            look(openWindow(8, dialog, AccessibilityWindowInfo.TYPE_SYSTEM))
            look(homeScreen)
            pass(1_500)
            look(homeScreen)
        })
        assertFalse("nor does a look right before the next visit change that", homeAfter {
            look(blocked)
            look(homeScreen)
            playing(2)
            pass(1_500)
            look(homeScreen)
            pass(100)
        })
        assertTrue("a visit ends", homeAfter {
            visiting = social
            playing(2)
            repeat(3) {
                look(blocked)
                pass(1_000)
            }
            visiting = null
        })
        enforcer.clear()
        playing(1)
        assertFalse("focus starts inside the app", quiet(blocked).sentHome)
        playing(1, 2)
        pass(5_000)
        assertTrue("its next video", quiet(blocked).sentHome)
        enforcer.clear()
        assertTrue("nobody listens without focus", listeners().isEmpty())
        playing(1)
        look(homeScreen)
        pass(300)
        look(blocked)
        pass(5_000)
        assertFalse("music goes on in an app that opens right after focus starts", quiet(blocked).sentHome)
        playing(1, 2)
        pass(5_000)
        assertTrue("and that app plays later", quiet(blocked).sentHome)
        assertFalse("music goes on after a pause between two visits", homeAfter(2) {
            look(blocked)
            playing()
            playing(2)
            pass(1_000)
            look(homeScreen)
            pass(1_000)
        })
        assertFalse("a player that has started and is silent", homeAfter {
            playing(2)
            shadowOf(app.getSystemService(AudioManager::class.java)).setIsMusicActive(false)
        })
        opened(3, "com.android.systemui")
        val shade = openWindow(3, screen, AccessibilityWindowInfo.TYPE_SYSTEM, focused = true)
        assertTrue("nobody knows what the notification shade hides", homeAfter {
            playing(2)
            look(shade)
            pass(1_000)
        })
        assertTrue("nor what a phone app does before it is listed", homeAfter {
            look(blocked)
            playing(2)
            pass(1_000)
            opened(4, "com.android.phone")
            look(blocked)
            pass(1_000)
        })
        enforcer.clear()
        pass(1_000)
        playing(1)
        look(shade, locked = true)
        pass(1_000)
        playing(1, 2)
        assertTrue("apps behind the lock screen have stopped", quiet(blocked).sentHome)
    }

    @Test fun `a sound that starts behind the cover does not wait for the next check`() {
        opened(1, social)
        val blocked = openWindow(1, screen, focused = true)
        val audio = shadowOf(app.getSystemService(AudioManager::class.java))
        fun pass(ms: Long) = ShadowSystemClock.advanceBy(Duration.ofMillis(ms))
        // Each frame of the breeze moves the clock a little.
        fun next(ms: Long) = assertEquals(ms.toDouble(), requireNotNull(look(blocked)).nextLook.toDouble(), 60.0)
        startOver(next = {})
        next(1_000)
        pass(500)
        checks = 0
        playing(1)
        assertEquals("a check is due anyway", 0, checks)
        playing()
        pass(500)
        next(500)
        pass(500)
        next(4_500)
        playing(1, usage = AudioAttributes.USAGE_NOTIFICATION)
        assertEquals("not the app", 0, checks)
        playing(2)
        assertEquals(1, checks)
        next(200)
        pass(150)
        playing(2, 3)
        assertEquals("many short sounds don't put it off", 1, checks)
        pass(50)
        audio.setIsMusicActive(false)
        repeat(5) {
            next(1_000)
            pass(1_000)
        }
        next(5_000)
        pass(5_000)
        audio.setIsMusicActive(true)
        assertTrue("it can be heard at last", requireNotNull(look(blocked)).askUsage)
        assertFalse(requireNotNull(look(blocked, inFront = listOf("messages", social))).sentHome)
        next(5_000)
        val smaller = openWindow(1, Rect(0, 100, 1080, 2400), focused = true)
        look(smaller)
        pass(1_000)
        assertTrue("a change is worth another check", requireNotNull(look(smaller)).askUsage)
        assertTrue(requireNotNull(look(smaller, inFront = listOf(social))).sentHome)
    }

    @Test fun `a call screen, a ring or the emergency dialer cancels a HOME that is waiting`() {
        opened(1, social)
        opened(2, home)
        val blocked = openWindow(1, screen, focused = true)
        /** With usage events that do not have the call yet. */
        fun goesHome() = requireNotNull(look(blocked)).run { sentHome || askUsage && requireNotNull(look(blocked, inFront = listOf(social))).sentHome }
        for (comes in listOf({ opened(3, "com.android.phone") }, { enforcer.callStarts() })) {
            look(blocked)
            ShadowSystemClock.advanceBy(Duration.ofMillis(1_000))
            assertTrue(requireNotNull(look(blocked)).askUsage)
            comes()
            assertFalse(requireNotNull(look(blocked, inFront = listOf(social))).sentHome || goesHome())
            ShadowSystemClock.advanceBy(Duration.ofMillis(500))
            assertFalse("only a cover that is up starts the wait", goesHome())
            ShadowSystemClock.advanceBy(Duration.ofMillis(999))
            assertFalse(goesHome())
            look(openWindow(2, screen, focused = true))

            look(blocked)
            comes()
            ShadowSystemClock.advanceBy(Duration.ofMillis(1_000))
            assertFalse("the main thread had no time for a look meanwhile", goesHome())
            look(openWindow(2, screen, focused = true))
        }
        assertEquals(0, homes())
    }

    /** The last look for HOME can come just before the words are due, and the one after that seconds later. */
    @Test fun `words on a cover that stays get one look of their own, in time`() {
        startOver(next = {})
        opened(1, social)
        val due = SystemClock.elapsedRealtime() + 1_500
        fun next() = requireNotNull(look(openWindow(1, screen))).nextLook
            .also { ShadowSystemClock.advanceBy(Duration.ofMillis(it)) }
        next()
        next()
        assertEquals(due, SystemClock.elapsedRealtime())
        assertTrue("only the safety check is left", next() > 4_000)
        main.idleFor(Duration.ofMillis(100))
        assertTrue(covers().single().panels().isNotEmpty())
    }

    @Test fun `without a quiet second the cover stays and soon says why`() {
        opened(1, social)
        look(openWindow(1, screen, focused = true))
        val cover = covers().single()
        repeat(60) { round ->
            ShadowSystemClock.advanceBy(Duration.ofMillis(300))
            look(openWindow(1, if (round % 2 == 0) bottom else screen, focused = true))
            main.idleFor(Duration.ofMillis(300))
            assertSame(cover, covers().single())
            assertEquals(screen, cover.bounds())
            assertEquals("round $round", round >= 2, cover.panels().isNotEmpty())
        }
        assertEquals(0, homes())
    }

    @Test fun `an allowed app opened right after a block is never sent Home or covered`() {
        opened(1, social)
        opened(2, home)
        opened(3, notes)
        quiet(openWindow(1, screen))
        ShadowSystemClock.advanceBy(Duration.ofMillis(300))
        look(openWindow(2, screen))
        // A late event from the app that has just closed says nothing about what is open.
        opened(1, social)
        repeat(10) {
            val seen = requireNotNull(look(openWindow(3, screen)))
            assertTrue(seen.otherApp && seen.blocked.isEmpty())
            assertTrue(covers().isEmpty())
            ShadowSystemClock.advanceBy(Duration.ofMillis(500))
        }
        assertEquals(1, homes())
    }

    @Test fun `an app that survives Home is covered in place and leaves the home screen usable`() {
        opened(1, home)
        opened(2, social)
        val popup = Rect(50, 100, 350, 500)
        repeat(2) { round ->
            assertEquals(round == 0, quiet(openWindow(1, screen), openWindow(2, popup)).sentHome)
            assertEquals(screen, covers().single().bounds())
            assertEquals(round + 1, homes())
        }
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        repeat(3) {
            val stays = requireNotNull(look(openWindow(1, screen), openWindow(2, popup)))
            assertTrue(stays.applied)
            assertEquals(popup, covers().single().bounds())
            ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        }
        assertEquals(2, homes())
        look(openWindow(1, screen))
        assertTrue(covers().isEmpty())
        assertTrue(quiet(openWindow(2, screen)).sentHome)
    }

    /** The list can still have the app half a second after it has left. HOME would close what has opened since. */
    @Test fun `without proof that the first Home did not work there is no second one, and the cover stays`() {
        val stale = openWindow(1, screen, focused = true)
        fun homesAfter(inFront: List<String> = listOf(social), window: AccessibilityWindowInfo = stale, meanwhile: () -> Unit = {}): Int {
            startOver()
            opened(1, social)
            assertTrue(quiet(stale).sentHome)
            val before = homes()
            ShadowSystemClock.advanceBy(Duration.ofMillis(300))
            meanwhile()
            repeat(20) {
                ShadowSystemClock.advanceBy(Duration.ofMillis(100))
                val look = requireNotNull(look(window))
                if (look.askUsage) look(window, inFront = inFront)
                // A phone app that has just opened takes the cover down for a moment.
                if (it >= 5) assertEquals(1, covers().size)
            }
            return homes() - before
        }
        assertEquals("it has not left", 1, homesAfter())
        assertEquals("the dialer is in front", 0, homesAfter(listOf("com.android.phone")))
        assertEquals("one app makes way for another", 0, homesAfter(emptyList()))
        assertEquals(0, homesAfter(listOf(notes, social)))
        assertEquals(0, homesAfter { opened(2, "com.android.phone") })
        assertEquals(0, homesAfter { opened(3, notes) })
        assertEquals(0, homesAfter { enforcer.callStarts() })
        val audio = app.getSystemService(AudioManager::class.java)
        assertEquals(0, homesAfter { audio.mode = AudioManager.MODE_IN_CALL })
        audio.mode = AudioManager.MODE_NORMAL
        assertEquals("the app goes on to its next window", 1, homesAfter(window = openWindow(5, screen, focused = true)) { opened(5, social) })
        assertEquals("our own card comes up", 1, homesAfter { opened(6, app.packageName) })
        assertEquals("the list is missing for a moment", 1, homesAfter { look() })
        opened(90, "com.android.systemui")
        assertEquals("the list has no app for a moment", 0, homesAfter(emptyList()) { look(system(90, statusBar)) })
    }

    /** Seen on Android 14 and 16: HOME came just after the allowed app got the focus, and closed it. */
    @Test fun `tapping the allowed app below a pop-up does not send it Home`() {
        opened(1, notes)
        opened(2, social)
        val popup = Rect(50, 100, 350, 500)
        fun popup(focused: Boolean = false) = openWindow(2, popup, focused = focused)
        repeat(3) {
            look(openWindow(1, screen), popup(focused = true))
            ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
            look(openWindow(1, screen, focused = true), popup())
            // While the allowed app moves to the front, Android leaves it out for a moment.
            val alone = requireNotNull(look(popup()))
            assertEquals(popup, covers().single().bounds())
            assertEquals(500L, alone.nextLook)
            ShadowSystemClock.advanceBy(Duration.ofMillis(200))
            assertEquals(300L, requireNotNull(look(popup())).nextLook)
            assertEquals(popup, covers().single().bounds())
            look(popup(), openWindow(1, screen, focused = true, layer = 3))
            assertTrue(covers().isEmpty())
        }
        assertEquals(0, homes())
    }

    /** The window lists of a run on Android 14, at half the size. HOME closed the allowed app there. */
    @Test fun `a pop-up that leaves the list and comes back with the focus does not send the allowed app Home`() {
        opened(1, notes)
        opened(2, social)
        opened(3, "com.android.systemui")
        opened(4, "com.android.systemui")
        val status = system(4, Rect(0, 0, 400, 21))
        // Android may have had nothing to report for a while before the tap. It may also drop the title bar first.
        for (quiet in listOf(0L, 5_000L)) for (bar in listOf(true, false)) {
            fun title(x: Int) = openWindow(3, Rect(x, 200, x + 192, 237), layer = 11)
            fun popup(x: Int, focused: Boolean = true) = openWindow(2, Rect(x, 200, x + 192, 560), layer = 10, focused = focused)
            fun after(millis: Long, vararg windows: AccessibilityWindowInfo) {
                ShadowSystemClock.advanceBy(Duration.ofMillis(millis))
                look(status, *windows)
                val covered = windows.filter { it.id == 2 }.map { Rect().also(it::getBoundsInScreen) }
                assertTrue("only ever the pop-up itself", covers().all { it.bounds() in covered.single() })
                assertEquals("$millis", covered.size, covers().size)
            }
            val allowed = openWindow(1, screen, focused = true, layer = 9)
            look(status, title(90), popup(90, focused = false), allowed)
            after(quiet + 64, title(90), allowed)
            after(22, title(52), allowed)
            after(295, *listOfNotNull(title(-106).takeIf { bar }, popup(-106)).toTypedArray())
            after(23, popup(-109))
            after(70, popup(-109))
            after(9, allowed)
        }
        assertEquals("HOME would close the allowed app", 0, homes())
    }

    @Test fun `a pop-up that is really alone goes Home`() {
        opened(1, notes)
        opened(2, social)
        val popup = Rect(50, 100, 350, 500)
        fun shared() = look(openWindow(1, screen, focused = true), openWindow(2, popup))
        fun alone(focused: Boolean) {
            shared()
            repeat(2) {
                assertFalse(requireNotNull(look(openWindow(2, popup, focused = focused))).sentHome)
                assertEquals("nothing of it is usable meanwhile", popup, covers().single().bounds())
                ShadowSystemClock.advanceBy(Duration.ofMillis(250))
            }
            assertTrue("nothing else came", quiet(openWindow(2, popup, focused = focused)).sentHome)
        }
        alone(focused = true)
        look(openWindow(1, screen, focused = true))
        alone(focused = false)
        look(openWindow(1, screen, focused = true))
        shared()
        look(openWindow(1, screen, focused = true))
        opened(3, social)
        assertTrue("opened again", quiet(openWindow(3, screen)).sentHome)
    }

    /** Android 8 leaves the home screen behind a pop-up in the list. Later ones list its title bar too. */
    @Test @Config(sdk = [26, 34]) fun `a pop-up over the home screen never covers more than itself`() {
        opened(1, home)
        opened(2, social)
        val popup = Rect(50, 100, 350, 500)
        val windows = arrayOf(openWindow(1, screen), openWindow(2, popup, focused = true))
        repeat(20) {
            look(*windows)
            assertEquals(popup, covers().single().bounds())
            main.idleFor(Duration.ofMillis(250))
        }
        assertTrue(quiet(*windows).sentHome)
        assertEquals(popup, covers().single().bounds())
    }

    @Test fun `half of a split screen that takes all of it is covered in full at once`() {
        opened(1, notes)
        opened(2, social)
        look(openWindow(1, top, focused = true), openWindow(2, bottom))
        val grown = openWindow(2, Rect(0, 100, 400, 800), focused = true)
        look(grown)
        assertEquals(screen, covers().single().bounds())
        assertTrue(quiet(grown).sentHome)
    }

    @Test fun `an app that grows as it opens over the home screen is covered in full at once`() {
        opened(1, home)
        opened(2, social)
        look(openWindow(1, screen, focused = true), openWindow(2, bottom))
        assertEquals(bottom, covers().single().bounds())
        look(openWindow(1, screen, focused = true), openWindow(2, screen))
        assertEquals(screen, covers().single().bounds())
        assertTrue(quiet(openWindow(1, screen), openWindow(2, screen, focused = true)).sentHome)
    }

    private val statusBar = Rect(0, 0, 400, 30)
    private val dialog = Rect(50, 300, 350, 500)
    private fun system(id: Int, bounds: Rect, focused: Boolean = false) =
        openWindow(id, bounds, AccessibilityWindowInfo.TYPE_SYSTEM, focused = focused)

    /** Android lists no app below a dialog that takes every touch, and ignores HOME while one has the focus. */
    @Test fun `an app that Android leaves out below a dialog is covered around it and sent Home`() {
        opened(90, "com.android.systemui")
        opened(91, "android")
        val windows = arrayOf(system(90, statusBar), system(91, dialog, focused = true))
        val first = requireNotNull(look(*windows))
        assertFalse("such a list is normal for a moment while apps change", first.askUsage)
        assertEquals(200L, first.nextLook)
        ShadowSystemClock.advanceBy(Duration.ofMillis(200))
        val second = requireNotNull(look(*windows))
        assertTrue(second.askUsage && second.nextLook == 0L)
        assertTrue(covers().isEmpty())

        val third = requireNotNull(look(*windows, inFront = listOf(social)))
        assertEquals(listOf(social), third.blocked)
        assertTrue(!third.sentHome && third.askUsage)
        assertEquals(setOf(Rect(0, 30, 400, 300), Rect(0, 300, 50, 500), Rect(350, 300, 400, 500), Rect(0, 500, 400, 800)),
            covers().map { it.bounds() }.toSet())
        repeat(20) {
            ShadowSystemClock.advanceBy(Duration.ofMillis(200))
            look(*windows, inFront = listOf(social))
        }
        assertEquals("HOME stops, the cover stays", 2, homes())
        assertEquals(4, covers().size)
    }

    @Test fun `an app missing from the list is not blocked on a guess`() {
        opened(90, "com.android.systemui")
        opened(91, "android")
        val windows = arrayOf(system(90, statusBar), system(91, dialog, focused = true))
        look(*windows)
        ShadowSystemClock.advanceBy(Duration.ofMillis(199))
        look(*windows, inFront = listOf(social))
        assertTrue("too early", covers().isEmpty())
        ShadowSystemClock.advanceBy(Duration.ofMillis(1))
        for (inFront in listOf(emptyList(), listOf(notes), listOf(home), listOf(social, notes))) {
            val look = requireNotNull(look(*windows, inFront = inFront))
            assertTrue(look.blocked.isEmpty() && covers().isEmpty())
            assertEquals("an app may still open below", 200L, look.nextLook)
        }
        // Usage events can be late. An app in the list settles it.
        opened(3, notes)
        assertFalse(requireNotNull(look(*windows, openWindow(3, screen), inFront = listOf(social))).askUsage)
        assertTrue(covers().isEmpty())
        assertEquals(0, homes())
    }

    private val divider = openWindow(6, Rect(0, 395, 400, 405), AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER, layer = 6)
    /** The power menu of Android 8, or "isn't responding". The list ends there, and even the status bar is missing. */
    private val takesAllTouches get() = takesAllTouches(dialog)
    private fun takesAllTouches(bounds: Rect) =
        arrayOf(openWindow(91, bounds, AccessibilityWindowInfo.TYPE_SYSTEM, layer = 0, focused = true))

    private fun splitScreen(upper: Int = 1) {
        opened(1, social)
        opened(2, notes)
        opened(90, "com.android.systemui")
        look(system(90, statusBar), openWindow(upper, top, focused = true), openWindow(3 - upper, bottom), divider)
        assertEquals(1, covers().size)
    }

    private fun Rect.without(vararg above: Rect) = Region(this).also { left -> above.forEach { left.op(it, Region.Op.DIFFERENCE) } }
    private fun covered() = Region().also { all -> covers().forEach { all.op(it.bounds(), Region.Op.UNION) } }

    /** Android 8 and 9 have only the half in use in front, later versions both. */
    private val splitInFront = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) listOf(listOf(social), listOf(notes))
        else listOf(listOf(social, notes))

    @Test @Config(sdk = [26, 28, 34]) fun `below a window that takes every touch a split screen stays covered where it was`() {
        for (upper in listOf(1, 2)) for (inFront in splitInFront) {
            splitScreen(upper)
            opened(91, "com.android.systemui")
            val half = if (upper == 1) top else bottom
            val first = requireNotNull(look(*takesAllTouches))
            assertEquals("with the first list", half.without(statusBar, dialog), covered())
            assertEquals(listOf(social), first.blocked)
            ShadowSystemClock.advanceBy(Duration.ofMillis(200))
            assertTrue(requireNotNull(look(*takesAllTouches)).askUsage)
            repeat(20) {
                look(*takesAllTouches, inFront = inFront)
                assertEquals(half.without(statusBar, dialog), covered())
                ShadowSystemClock.advanceBy(Duration.ofMillis(200))
            }
            look(system(90, statusBar), openWindow(upper, top, focused = true), openWindow(3 - upper, bottom), divider)
            assertEquals(half.without(statusBar), covered())
            assertEquals(1, covers().size)
            startOver()
        }
        assertEquals(0, homes())
    }

    @Test @Config(sdk = [26, 28, 34]) fun `below a window that takes every touch an app alone stays covered around it`() {
        opened(1, social)
        opened(90, "com.android.systemui")
        quiet(system(90, statusBar), openWindow(1, screen, focused = true))
        main.idleFor(Duration.ofMillis(100))
        val sent = homes()
        look(*takesAllTouches)
        assertEquals(screen.without(statusBar, dialog), covered())
        assertEquals("HOME has just gone out", sent, homes())
        look(system(90, statusBar), openWindow(1, screen, focused = true))
        assertEquals(screen.without(statusBar), covered())
    }

    /** A cover may be wrong for no longer than it takes to hear of the next app. */
    @Test @Config(sdk = [26, 28, 34]) fun `the places below such a window go as soon as another app opens`() {
        for (app in listOf(notes, home, "com.android.phone", "example.emergency")) for (split in listOf(false, true)) {
            fun below() {
                if (split) splitScreen() else {
                    opened(1, social)
                    look(openWindow(1, screen, focused = true))
                }
                look(*takesAllTouches)
                assertFalse(covered().isEmpty)
            }
            // The allowed half is no other app, unless it shows up in full.
            if (!split || app != notes) {
                below()
                opened(20, app)
                look(*takesAllTouches)
                assertTrue("$app reports itself", covers().isEmpty())
                ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
                look(*takesAllTouches)
                assertTrue("$app is still there", covers().isEmpty())
                startOver()

                below()
                ShadowSystemClock.advanceBy(Duration.ofMillis(200))
                look(*takesAllTouches, inFront = listOf(app))
                assertTrue("usage events name $app", covers().isEmpty())
                look(*takesAllTouches)
                assertTrue(covers().isEmpty())
                startOver()
            }
            below()
            opened(20, app)
            look(*takesAllTouches, openWindow(20, screen, layer = 5))
            assertTrue("$app is listed", covers().isEmpty())
            startOver()
        }
        splitScreen()
        look(*takesAllTouches)
        ShadowSystemClock.advanceBy(Duration.ofMillis(200))
        look(*takesAllTouches, inFront = emptyList())
        assertEquals("the app is changing its own screen", top.without(statusBar, dialog), covered())
        assertEquals(0, homes())
    }

    /** It may fill the screen now, and nothing but the list would say so. */
    @Test @Config(sdk = [26, 28, 34]) fun `the places below such a window go as soon as the allowed half opens another window`() {
        // During a visit the other blocked app is an allowed one.
        for ((allowed, rule) in listOf(notes to setOf(social), notes to setOf(social, notes))) {
            visiting = allowed
            fun look(vararg windows: AccessibilityWindowInfo) =
                look(*windows, rule = BlockDecider.Rule(BlockMode.BLOCK_SELECTED, rule))
            opened(1, social)
            opened(2, allowed)
            look(openWindow(1, top, focused = true), openWindow(2, bottom), divider)
            look(*takesAllTouches)
            opened(2, allowed)
            look(*takesAllTouches)
            assertEquals("the window it had is no news", top.without(dialog), covered())
            opened(20, allowed)
            repeat(5) {
                look(*takesAllTouches)
                assertTrue(covers().isEmpty())
                ShadowSystemClock.advanceBy(Duration.ofMillis(200))
            }
            startOver()
        }
    }

    /** They report themselves at once, and the list can be 450 ms behind. */
    @Test @Config(sdk = [26, 28, 34]) fun `the volume panel and the like take no place below such a window`() {
        splitScreen()
        look(*takesAllTouches)
        opened(94, "com.android.systemui")
        look(*takesAllTouches)
        assertEquals(top.without(statusBar, dialog), covered())
    }

    /** On Android 8 it belongs to the same app as the volume panel, but it is a screen of its own. */
    @Test @Config(sdk = [26, 28]) fun `Recents takes the places below such a window once usage events name it`() {
        for (split in listOf(true, false)) {
            if (split) splitScreen() else {
                opened(1, social)
                look(openWindow(1, screen, focused = true))
            }
            look(*takesAllTouches)
            opened(20, "com.android.systemui")
            look(*takesAllTouches)
            assertFalse(covers().isEmpty())
            ShadowSystemClock.advanceBy(Duration.ofMillis(200))
            assertTrue(requireNotNull(look(*takesAllTouches)).askUsage)
            repeat(3) {
                look(*takesAllTouches, inFront = listOf("com.android.systemui").takeIf { _ -> it != 1 })
                assertTrue(covers().isEmpty())
            }
            startOver()
        }
        assertEquals(0, homes())
    }

    @Test @Config(sdk = [34]) fun `usage events without one of the apps end the places below such a window`() {
        val popUp = Rect(20, 60, 200, 260)
        val split = arrayOf(openWindow(1, top, focused = true), openWindow(2, bottom), divider)
        val popUps = arrayOf(openWindow(1, popUp, layer = 2), openWindow(2, screen, layer = 1, focused = true))
        for (windows in listOf(split, popUps)) {
            fun below() {
                opened(1, social)
                opened(2, notes)
                look(openWindow(99, screen, layer = 0), *windows)
                look(*takesAllTouches)
                ShadowSystemClock.advanceBy(Duration.ofMillis(200))
                look(*takesAllTouches, inFront = listOf(notes, social))
                assertFalse("the home screen is behind them", covered().isEmpty)
            }
            below()
            look(*takesAllTouches, inFront = listOf(notes))
            assertTrue("the allowed app has the screen", covers().isEmpty())
            look(*takesAllTouches)
            assertTrue(covers().isEmpty())
            startOver()

            below()
            look(*takesAllTouches, inFront = listOf(social))
            assertEquals("the blocked app has it", screen.without(dialog), covered())
            startOver()
        }
    }

    /** Apps that are all over the screen are often listed for a moment after another one has come over them. */
    @Test @Config(sdk = [34]) fun `an app behind the blocked one is not missed below such a window`() {
        opened(1, social)
        opened(2, notes)
        look(openWindow(2, screen, layer = 1), openWindow(1, screen, layer = 2, focused = true))
        look(*takesAllTouches)
        ShadowSystemClock.advanceBy(Duration.ofMillis(200))
        val look = look(*takesAllTouches, inFront = listOf(social))
        assertEquals(screen.without(dialog), covered())
        assertTrue("its place is known", look?.noApp == true)
    }

    @Test @Config(sdk = [26, 28, 34]) fun `a split screen that is not listed before such a window opens leaves the allowed half free`() {
        // The app that was there keeps its window. Android 8 and 9 name only the one in use.
        for ((before, comes, free) in listOf(
            Triple(social, listOf(notes, social), true), Triple(notes, listOf(social), true),
            Triple(social, listOf(home, social), false), Triple(home, listOf(social), false)
        )) {
            opened(1, before)
            look(openWindow(1, screen, focused = true))
            comes.forEachIndexed { i, app -> opened(20 + i, app) }
            look(*takesAllTouches)
            repeat(5) {
                ShadowSystemClock.advanceBy(Duration.ofMillis(200))
                look(*takesAllTouches, inFront = if (free) splitInFront.first() else listOf(social))
                assertEquals(free, covers().isEmpty())
            }
            startOver()
        }

        opened(1, social)
        look(openWindow(1, screen, focused = true))
        look(*takesAllTouches)
        opened(20, notes)
        look(*takesAllTouches)
        ShadowSystemClock.advanceBy(Duration.ofMillis(200))
        look(*takesAllTouches, inFront = listOf(notes))
        assertTrue(covers().isEmpty())
        look(*takesAllTouches, inFront = listOf(social))
        assertEquals("one came after the other", screen.without(dialog), covered())
    }

    @Test @Config(sdk = [26, 28, 34]) fun `a call that the phone app opens from one half takes the places below such a window`() {
        opened(1, social)
        opened(2, "com.android.phone")
        look(openWindow(1, top), openWindow(2, bottom, focused = true), divider)
        look(*takesAllTouches)
        assertEquals(top.without(dialog), covered())
        opened(20, "com.android.phone")
        assertTrue(covers().isEmpty())
        repeat(5) {
            look(*takesAllTouches)
            assertTrue(covers().isEmpty())
            ShadowSystemClock.advanceBy(Duration.ofMillis(200))
        }
    }

    @Test @Config(sdk = [26, 28, 34]) fun `a blocked pop-up stays covered below such a window while another app is in use`() {
        val popUp = Rect(20, 60, 200, 260)
        val popUpInFront = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) listOf(notes) else listOf(notes, social)
        opened(1, social)
        opened(2, notes)
        look(openWindow(2, screen, layer = 1, focused = true), openWindow(1, popUp, layer = 2))
        repeat(5) {
            look(*takesAllTouches, inFront = popUpInFront.takeIf { _ -> it > 0 })
            assertEquals(popUp.without(), covered())
            ShadowSystemClock.advanceBy(Duration.ofMillis(200))
        }
    }

    @Test @Config(sdk = [26, 28, 34]) fun `the places below such a window go with a ring, the lock screen and a turned display`() {
        splitScreen()
        look(*takesAllTouches)
        enforcer.callStarts()
        assertTrue(covers().isEmpty())
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        look(*takesAllTouches, inFront = splitInFront.first())
        assertTrue("it may be ringing there", covers().isEmpty())

        splitScreen()
        enforcer.clear()
        look(*takesAllTouches)
        assertTrue("another focus session", covers().isEmpty())

        splitScreen()
        look(*takesAllTouches)
        look(*takesAllTouches, locked = true)
        assertTrue(covers().isEmpty())
        look(*takesAllTouches)
        assertTrue(covers().isEmpty())

        splitScreen()
        look(*takesAllTouches)
        RuntimeEnvironment.setQualifiers("+land")
        look(*takesAllTouches)
        assertTrue(covers().isEmpty())
        ShadowSystemClock.advanceBy(Duration.ofMillis(200))
        look(*takesAllTouches, inFront = splitInFront.first())
        assertTrue("the allowed half is somewhere too", covers().isEmpty())
        startOver()

        look(openWindow(99, screen, layer = 1), openWindow(1, screen, layer = 2, focused = true))
        look(*takesAllTouches)
        RuntimeEnvironment.setQualifiers("+port")
        look(*takesAllTouches)
        assertTrue(covers().isEmpty())
        ShadowSystemClock.advanceBy(Duration.ofMillis(200))
        look(*takesAllTouches, inFront = listOf(social))
        assertEquals("over the home screen it fills the display", screen.without(dialog), covered())
    }

    @Test fun `a window the blocked app opens itself does not take its cover away`() {
        splitScreen()
        look(*takesAllTouches)
        opened(7, social)
        look(*takesAllTouches)
        assertEquals(top.without(statusBar, dialog), covered())
    }

    /** Up to Android 12L an app that starts reports a picture first, and that is never listed. */
    @Test fun `a window that was never listed does not count as opening for ever`() {
        opened(1, social)
        opened(20, notes)
        look(openWindow(1, screen, focused = true))
        ShadowSystemClock.advanceBy(Duration.ofMillis(500))
        look(*takesAllTouches)
        assertEquals(screen.without(dialog), covered())
    }

    /** The list can be in the middle of a change when such a window opens. */
    @Test @Config(sdk = [26, 28, 34]) fun `an app that was just leaving for the home screen does not stay covered below such a window`() {
        opened(1, social)
        // With the focus at home it gets the same half a second as in the list.
        for ((homeInUse, looks) in listOf(false to 1, true to 3)) {
            look(openWindow(99, screen, focused = homeInUse, layer = 1), openWindow(1, screen, focused = !homeInUse, layer = 2))
            look(*takesAllTouches)
            repeat(looks) {
                ShadowSystemClock.advanceBy(Duration.ofMillis(200))
                look(*takesAllTouches, inFront = listOf(home))
            }
            assertTrue(covers().isEmpty())
            startOver()
        }
    }

    @Test @Config(sdk = [26, 28, 34]) fun `a dialog over the half in use does not take the cover off the other half`() {
        opened(1, notes)
        opened(2, social)
        look(openWindow(1, top, focused = true), openWindow(2, bottom), divider)
        repeat(10) {
            look(*takesAllTouches(top))
            assertEquals(bottom.without(), covered())
            ShadowSystemClock.advanceBy(Duration.ofMillis(200))
        }
    }

    /** An allowed floating window keeps its place, and a keyboard that closes leaves none behind. */
    @Test @Config(sdk = [26, 28, 34]) fun `below such a window covers keep off what lay over the app`() {
        opened(1, social)
        opened(92, "example.overlay")
        opened(3, notes)
        val timer = Rect(300, 600, 380, 680)
        val videoCall = Rect(20, 40, 200, 140)
        val keyboard = Rect(0, 550, 400, 800)
        // Nothing has the focus while such a window opens.
        look(openWindow(1, screen, layer = 1), system(92, timer), openWindow(3, videoCall, pip = true),
            openWindow(95, keyboard, AccessibilityWindowInfo.TYPE_INPUT_METHOD))
        assertEquals(screen.without(timer, videoCall, keyboard), covered())
        look(*takesAllTouches)
        assertEquals(screen.without(timer, videoCall, dialog), covered())
        ShadowSystemClock.advanceBy(Duration.ofMillis(200))
        look(*takesAllTouches, inFront = listOf(social))
        assertEquals(screen.without(timer, videoCall, dialog), covered())
        val moved = Rect(20, 600, 100, 680)
        look(*takesAllTouches, system(92, moved))
        assertEquals("only where it is now", screen.without(moved, videoCall, dialog), covered())
    }

    @Test fun `a closing picture-in-picture window leaves no place below such a window`() {
        opened(1, social)
        look(openWindow(99, screen, layer = 1), openWindow(1, Rect(200, 600, 380, 700), layer = 2, pip = true))
        assertFalse(covers().isEmpty())
        look(*takesAllTouches)
        assertTrue(covers().isEmpty())
    }

    @Test @Config(sdk = [34]) fun `an app on another display has no place below a window on this one`() {
        opened(1, social)
        opened(2, notes)
        assertEquals(listOf(social), look(openWindow(2, screen), openWindow(1, screen, display = 1))?.blocked)
        assertEquals(emptyList<String>(), look(*takesAllTouches)?.blocked)
    }

    @Test fun `while one app makes way for another the old place is not covered`() {
        opened(1, social)
        opened(90, "com.android.systemui")
        look(system(90, statusBar), openWindow(1, screen, focused = true))
        look(system(90, statusBar))
        assertTrue("nothing takes the touches", covers().isEmpty())
    }

    /** The notification shade, and the power menu since Android 9. Only they know where they let something through. */
    private fun fillsTheScreen(id: Int = 92, app: String = "com.android.systemui") =
        system(id, screen, focused = true).also { opened(id, app) }
    private fun covers(type: Int) = covers().filter { it.window().type == type }
    private fun belowSystem() = covers(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
    private fun aboveAll() = covers(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)

    /** @return how many events screen readers get. */
    private fun announce(window: View): Int {
        val manager = shadowOf(app.getSystemService(AccessibilityManager::class.java))
        manager.setEnabled(true)
        val before = manager.sentAccessibilityEvents.size
        window.sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        return manager.sentAccessibilityEvents.size - before
    }

    @Test @Config(sdk = [26, 28, 34]) fun `behind the notification shade and the power menu a blocked app stays covered below them`() {
        // Up to Android 10 the status bar itself grows into the shade.
        for (id in listOf(90, 92)) for (upper in listOf(1, 2)) for (inFront in splitInFront + listOf(emptyList())) {
            splitScreen(upper)
            assertTrue("never in advance", belowSystem().isEmpty())
            val half = if (upper == 1) top else bottom
            look(fillsTheScreen(id))
            assertTrue("nothing lies over its buttons", aboveAll().isEmpty())
            assertEquals(half.without(statusBar).takeIf { id == 92 } ?: half.without(), covered())
            repeat(20) {
                ShadowSystemClock.advanceBy(Duration.ofMillis(200))
                assertEquals(200L, look(fillsTheScreen(id), inFront = inFront)?.nextLook)
            }
            main.idleFor(Duration.ofSeconds(1))
            val cover = belowSystem().single()
            val out = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            assertEquals("a tap meant for what opens next goes through", out, cover.window().flags and out)
            assertTrue("no words", cover.panels().isEmpty())
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, cover.importantForAccessibility)
            assertEquals(0, announce(cover))
            assertNotEquals("its token puts every window above the shade", service.get(), cover.context)

            look(system(90, statusBar), openWindow(upper, top, focused = true), openWindow(3 - upper, bottom), divider)
            assertTrue(belowSystem().isEmpty())
            assertEquals(half.without(statusBar), covered())
            startOver()
        }
        assertEquals(0, homes())
    }

    @Test @Config(sdk = [26, 28, 34]) fun `behind the shade an app alone stays covered and is not sent Home`() {
        opened(1, social)
        look(openWindow(1, screen, focused = true))
        look(fillsTheScreen())
        assertEquals(screen, belowSystem().single().bounds())
        repeat(10) {
            ShadowSystemClock.advanceBy(Duration.ofMillis(200))
            val look = requireNotNull(look(fillsTheScreen(), inFront = listOf(social)))
            assertTrue(look.noApp && look.blocked.isEmpty())
        }
        assertEquals(screen, belowSystem().single().bounds())
        startOver()

        val popUp = Rect(20, 60, 200, 260)
        opened(1, social)
        look(openWindow(99, screen, layer = 1), openWindow(1, popUp, layer = 2, focused = true))
        repeat(5) {
            look(fillsTheScreen(), inFront = listOf(social).takeIf { _ -> it > 0 })
            assertEquals("the home screen around it stays free", popUp, belowSystem().single().bounds())
            ShadowSystemClock.advanceBy(Duration.ofMillis(200))
        }
        assertEquals(0, homes())
    }

    /** A surface of ours on the screen. The app hangs it into its window, and there it stays in whatever state we gave it. */
    @Implements(SurfaceControl::class)
    class Layer : ShadowSurfaceControl() {
        var window: Int? = null
        var visible = false
        /** How often a view of ours was put into it. */
        var views = 0

        companion object {
            @JvmStatic @Implementation(minSdk = 34) fun nativeCopyFromSurfaceControl(surface: Long) = surface
        }
    }

    @Implements(SurfaceControl.Transaction::class, minSdk = 34)
    class LayerChanges {
        @RealObject private lateinit var changes: SurfaceControl.Transaction
        @Implementation protected fun setVisibility(surface: SurfaceControl, visible: Boolean) =
            changes.also { Shadow.extract<Layer>(surface).visible = visible }
        @Implementation protected fun reparent(surface: SurfaceControl, parent: SurfaceControl?) =
            changes.also { if (parent == null) Shadow.extract<Layer>(surface).window = null else Shadow.extract<Layer>(parent).views++ }
    }

    /** Takes down what we ask for, and does what the apps would do. */
    @Implements(AccessibilityService::class)
    class WindowsWithCards : ShadowAccessibilityService() {
        val attached = mutableListOf<Pair<Int, SurfaceControl>>()
        /** Windows of apps whose main thread is busy. They do what we ask later. */
        val busy = mutableSetOf<Int>()
        private val waiting = mutableListOf<Pair<Int, Layer>>()
        fun layers() = attached.map { Shadow.extract<Layer>(it.second) }.distinct()
        fun inside() = layers().filter { it.visible }.mapNotNullTo(HashSet()) { it.window }

        /** An app that stops lets its surface go. It comes back with another one in the same window, without what was in the old one. */
        fun newSurface(window: Int) = layers().filter { it.window == window }.forEach { it.window = null }

        fun catchUp() {
            busy.clear()
            waiting.forEach { (window, layer) -> layer.window = window }
            waiting.clear()
        }

        @Implementation(minSdk = 34) protected fun attachAccessibilityOverlayToWindow(window: Int, surface: SurfaceControl) {
            attached += window to surface
            val layer = Shadow.extract<Layer>(surface)
            if (window in busy) waiting += window to layer else layer.window = window
        }
    }

    /** Robolectric has no bitmaps of this kind. */
    @Implements(Bitmap::class)
    class HardwareBitmap : ShadowNativeBitmap() {
        @RealObject private lateinit var bitmap: Bitmap
        @Implementation protected fun copy(config: Bitmap.Config, mutable: Boolean) = bitmap
        @Implementation(minSdk = 31) protected fun getHardwareBuffer() =
            HardwareBuffer.create(bitmap.width, bitmap.height, HardwareBuffer.RGBA_8888, 1, HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE)
    }

    /** What Android answers when it is out of memory for them. */
    @Implements(Bitmap::class)
    class NoHardwareBitmap : ShadowNativeBitmap() {
        @Implementation protected fun copy(config: Bitmap.Config, mutable: Boolean): Bitmap? = null
    }

    private val cards get() = Shadow.extract<WindowsWithCards>(service.get())

    @Config(sdk = [34], shadows = [WindowsWithCards::class, Layer::class, LayerChanges::class, HardwareBitmap::class])
    @Test fun `a blocked app keeps a cover inside its window where the list no longer has it`() {
        opened(1, social)
        opened(2, notes)
        look(openWindow(2, screen, focused = true))
        assertTrue(cards.attached.isEmpty())

        look(openWindow(1, top, focused = true), openWindow(2, bottom))
        assertEquals("only the blocked app", setOf(1), cards.inside())
        look()
        assertEquals("in Recents", setOf(1), cards.inside())
        look(openWindow(99, screen, focused = true))
        assertEquals("over the home screen", setOf(1), cards.inside())

        visiting = social
        look(openWindow(99, screen, focused = true))
        assertTrue("no longer blocked", cards.inside().isEmpty())
        visiting = null
        look(openWindow(1, screen, focused = true))
        assertEquals(setOf(1), cards.inside())
        enforcer.clear()
        assertTrue("focus has ended, or the screen is off", cards.inside().isEmpty())
    }

    /** From a log of Android 17. Our own screen had just opened and closed, and kept the main thread busy for three seconds. */
    @Config(sdk = [34], shadows = [WindowsWithCards::class, Layer::class, LayerChanges::class, HardwareBitmap::class])
    @Test fun `a blocked app that left and came back while we were busy is covered again`() {
        val blocked = openWindow(1, screen, focused = true)
        opened(1, social)
        look(blocked)
        assertEquals(setOf(1), cards.inside())

        ShadowSystemClock.advanceBy(Duration.ofMillis(6_300))
        cards.newSurface(1)
        opened(5, app.packageName)
        opened(99, home)
        opened(1, social)
        look(blocked)
        assertEquals("no list without it was ever read", setOf(1), cards.inside())
    }

    @Config(sdk = [34], shadows = [WindowsWithCards::class, Layer::class, LayerChanges::class, HardwareBitmap::class])
    @Test fun `the cover inside a window is put there again at every look`() {
        fun timesPut(vararg windows: AccessibilityWindowInfo) = cards.attached.size.let { before ->
            look(*windows)
            cards.attached.size - before
        }
        val blocked = openWindow(1, screen, focused = true)
        opened(1, social)
        assertEquals(1, timesPut(openWindow(1, Rect(100, 200, 300, 600), focused = true)))
        repeat(3) {
            ShadowSystemClock.advanceBy(Duration.ofMillis(5_000))
            assertEquals("the window can have a new surface", 1, timesPut(blocked))
        }
        assertEquals("the list does not have it", 0, timesPut(openWindow(99, screen, focused = true)))
        assertEquals("it is larger than any screen, and Android cuts it", 1, timesPut(openWindow(1, Rect(0, 0, 800, 400), focused = true)))
        assertEquals("always the same cover", 1, cards.attached.map { it.second }.toSet().size)
    }

    @Config(sdk = [34], shadows = [WindowsWithCards::class, Layer::class, LayerChanges::class, HardwareBitmap::class])
    @Test fun `a busy app that hangs the cover into its window too late shows nothing of it`() {
        val window = openWindow(1, screen, focused = true)
        opened(1, social)
        cards.busy += 1
        look(window)
        visiting = social
        look(window)
        cards.catchUp()
        assertTrue("nobody would take it away again", cards.inside().isEmpty())
    }

    /** From Android 15 on the system never lets go of one that was in a window, and has 4096 for all apps together. */
    @Config(sdk = [34], shadows = [WindowsWithCards::class, Layer::class, LayerChanges::class, HardwareBitmap::class])
    @Test fun `every window that opens gets one of the same few covers`() {
        for (id in 1..60) {
            opened(id, social)
            look(openWindow(id, screen, focused = true))
            assertTrue("window $id", id in cards.inside())
        }
        assertEquals("eight windows that the list no longer has, and the last one", 9, cards.layers().size)
        repeat(20) {
            visiting = social
            look(openWindow(60, screen, focused = true))
            assertTrue(cards.inside().isEmpty())
            visiting = null
            look(openWindow(60, screen, focused = true))
            assertEquals(setOf(60), cards.inside())
            enforcer.clear()
            look(openWindow(60, screen, focused = true))
            assertEquals("after the screen was off", setOf(60), cards.inside())
        }
        assertEquals(9, cards.layers().size)
    }

    @Config(sdk = [34], shadows = [WindowsWithCards::class, Layer::class, LayerChanges::class, HardwareBitmap::class])
    @Test fun `no cover is left when the service is disconnected`() {
        for (id in 1..12) {
            opened(id, social)
            look(openWindow(id, screen, focused = true))
        }
        visiting = social
        look(openWindow(12, screen, focused = true))
        visiting = null
        look(openWindow(12, screen, focused = true))
        val all = cards.attached.map { it.second }.distinct()
        assertTrue(all.size > 1 && all.all { it.isValid })
        enforcer.close()
        assertEquals("in a window or not", emptyList<SurfaceControl>(), all.filter { it.isValid })
    }

    @Config(sdk = [34], shadows = [WindowsWithCards::class, Layer::class, LayerChanges::class, HardwareBitmap::class])
    @Test fun `a busy app never gets the cover of another app`() {
        val other = "example.other"
        val rule = BlockDecider.Rule(BlockMode.BLOCK_SELECTED, setOf(social, other))
        opened(1, social)
        opened(2, other)
        cards.busy += 1
        look(openWindow(1, screen, focused = true), rule = rule)
        visiting = social
        look(openWindow(2, screen, focused = true), rule = rule)
        assertEquals(setOf(2), cards.inside())
        cards.catchUp()
        assertEquals("nothing where it is allowed by now, and the other app stays covered", setOf(2), cards.inside())
    }

    @Config(sdk = [34], shadows = [WindowsWithCards::class, Layer::class, LayerChanges::class, HardwareBitmap::class])
    @Test fun `a cover that a busy app takes back to its old window is there again at the next look`() {
        opened(1, social)
        cards.busy += 1
        look(openWindow(1, screen, focused = true))
        visiting = social
        look(openWindow(1, screen, focused = true))
        visiting = null
        opened(2, social)
        look(openWindow(2, screen, focused = true))
        assertEquals(setOf(2), cards.inside())
        cards.catchUp()
        assertEquals("the same one, and the app is blocked here too", setOf(1), cards.inside())
        look(openWindow(2, screen, focused = true))
        assertEquals(setOf(2), cards.inside())
    }

    @Config(sdk = [34], shadows = [WindowsWithCards::class, Layer::class, LayerChanges::class, HardwareBitmap::class])
    @Test fun `a cover that is used again has a view for the touches again`() {
        val window = openWindow(1, screen, focused = true)
        opened(1, social)
        for (time in 1..3) {
            visiting = null
            look(window)
            look(window)
            assertEquals(time, cards.layers().single().views)
            assertEquals("the one from before is gone", 1, viewsInWindows())
            visiting = social
            look(window)
            assertEquals(0, viewsInWindows())
        }
    }

    /** Views of ours that are in a surface instead of a window of their own. */
    private fun viewsInWindows() = Class.forName("android.view.WindowManagerGlobal").let {
        ReflectionHelpers.getField<List<*>>(ReflectionHelpers.callStaticMethod(it, "getInstance"), "mWindowlessRoots").size
    }

    @Config(sdk = [34], shadows = [WindowsWithCards::class, Layer::class, LayerChanges::class, HardwareBitmap::class])
    @Test fun `covers inside windows that never come back are not kept for ever`() {
        for (id in 1..12) {
            opened(id, social)
            look(openWindow(id, screen, focused = true))
        }
        look(openWindow(99, screen, focused = true))
        assertEquals("the last eight", (5..12).toSet(), cards.inside())
    }

    /** The one inside would stay when the other one goes for the phone app, and fill a see-through window with our colour. */
    @Config(sdk = [34], shadows = [WindowsWithCards::class, Layer::class, LayerChanges::class, HardwareBitmap::class])
    @Test fun `what a blocked app floats over others is covered from outside only`() {
        opened(5, social)
        opened(2, notes)
        look(system(5, top), openWindow(2, screen, focused = true))
        assertEquals(top, covers().single().bounds())
        assertTrue(cards.attached.isEmpty())
        opened(3, "com.android.phone")
        look(system(5, top), openWindow(3, screen, focused = true))
        assertTrue(covers().isEmpty() && cards.attached.isEmpty())
    }

    /** HOME goes out at once, but the app stays in sight until Android has closed it. Only usage events tell that it is there. */
    @Config(sdk = [34], shadows = [WindowsWithCards::class, Layer::class, LayerChanges::class, HardwareBitmap::class])
    @Test fun `a blocked app that opens below another app's see-through window is covered inside its own`() {
        val window = system(93, allButAStrip, focused = true)
        fun lookBelow(vararg inFront: String) = requireNotNull(look(window, inFront = inFront.toList()))
        opened(93, "example.overlay")
        opened(2, notes)
        look(window)
        ShadowSystemClock.advanceBy(Duration.ofMillis(200))
        assertTrue(lookBelow(social).sentHome)
        assertTrue("it has not told us its window yet", cards.attached.isEmpty())
        opened(1, social)
        lookBelow(social)
        assertEquals(setOf(1), cards.inside())

        lookBelow(home)
        lookBelow(notes)
        assertEquals("only in its own window", setOf(1), cards.inside())
        cards.attached.clear()
        lookBelow(social)
        assertEquals("it can have a new surface", listOf(1), cards.attached.map { it.first })
        lookBelow(social)
        assertEquals("or get it a moment later", 2, cards.attached.size)
        opened(4, social)
        lookBelow(social)
        assertEquals("a second screen of it", setOf(1, 4), cards.inside())

        visiting = social
        lookBelow(social)
        assertTrue("no longer blocked", cards.inside().isEmpty())
    }

    /** Until the list has such a window, nothing tells what kind it is. */
    @Config(sdk = [34], shadows = [WindowsWithCards::class, Layer::class, LayerChanges::class, HardwareBitmap::class])
    @Test fun `a window of an app that the list leaves out loses its cover inside once it turns out to float`() {
        val window = system(93, allButAStrip, focused = true)
        opened(93, "example.overlay")
        opened(1, social)
        opened(5, social)
        look(window)
        ShadowSystemClock.advanceBy(Duration.ofMillis(200))
        look(window, inFront = listOf(social))
        assertEquals(setOf(1, 5), cards.inside())
        opened(3, "com.android.phone")
        look(system(5, top), openWindow(3, screen, focused = true))
        assertEquals(setOf(1), cards.inside())
        assertTrue(covers().isEmpty())
    }

    /** Nothing hides it then. HOME can't wait until it plays something, and the block must not count as confirmed. */
    @Config(sdk = [34], shadows = [WindowsWithCards::class, Layer::class, LayerChanges::class, HardwareBitmap::class])
    @Test fun `a blocked app that has not reported a window for its cover is sent Home at once`() {
        fun lookUntilNamed(): WindowEnforcer.Look {
            look(system(90, statusBar))
            ShadowSystemClock.advanceBy(Duration.ofMillis(200))
            return requireNotNull(look(system(90, statusBar), inFront = listOf(social)))
        }
        assertTrue(lookUntilNamed().run { sentHome && applied })
        assertTrue(cards.attached.isEmpty())

        enforcer.clear()
        app.getSystemService(AudioManager::class.java).mode = AudioManager.MODE_IN_CALL
        assertFalse("HOME would close the call", lookUntilNamed().run { sentHome || applied })
        opened(1, social)
        assertTrue(lookUntilNamed().applied)
        assertEquals(setOf(1), cards.inside())
        assertEquals(1, homes())
    }

    @Config(sdk = [34], shadows = [WindowsWithCards::class, Layer::class, LayerChanges::class, NoHardwareBitmap::class])
    @Test fun `a blocked app is sent Home at once when Android has no memory for its cover`() {
        opened(1, social)
        assertTrue(requireNotNull(look(openWindow(1, screen, focused = true))).run { sentHome && applied })
        assertTrue(cards.attached.isEmpty())
    }

    /** One cover from outside hides all of them. One inside a window hides only that window. */
    @Config(sdk = [34], shadows = [WindowsWithCards::class, Layer::class, LayerChanges::class, HardwareBitmap::class])
    @Test fun `every window of a blocked app gets its own cover`() {
        val popUp = Rect(50, 100, 350, 300)
        for (id in listOf(1, 3, 11, 13)) opened(id, social)
        opened(2, notes)
        look(openWindow(3, popUp, focused = true), openWindow(1, screen))
        assertEquals("on its way Home", setOf(1, 3), cards.inside())
        look(openWindow(13, popUp, focused = true), openWindow(11, top), openWindow(2, bottom))
        assertTrue("beside an allowed app: ${cards.inside()}", cards.inside().containsAll(setOf(11, 13)))
        assertTrue(2 !in cards.inside())
    }

    @Config(sdk = [34], shadows = [WindowsWithCards::class, Layer::class, LayerChanges::class, HardwareBitmap::class])
    @Test fun `what a blocked app floats over its own window is covered from outside`() {
        val head = Rect(320, 300, 400, 380)
        opened(5, social)
        look(system(5, head), openWindow(99, screen, layer = 0, focused = true))
        assertEquals(head, covers().single().bounds())
        opened(1, social)
        opened(2, notes)
        for (window in listOf(openWindow(1, screen, focused = true), openWindow(1, top, focused = true))) {
            look(system(5, head), window, openWindow(2, bottom, layer = 0))
            assertEquals(setOf(1), cards.inside())
            assertEquals(head, covers().single().bounds())
        }
    }

    @Config(sdk = [34], shadows = [WindowsWithCards::class, Layer::class, LayerChanges::class, HardwareBitmap::class])
    @Test fun `of an app that the list leaves out only the last windows get a cover inside`() {
        opened(93, "example.overlay")
        for (id in 1..12) opened(id, social)
        look(system(93, screen, focused = true))
        ShadowSystemClock.advanceBy(Duration.ofMillis(200))
        look(system(93, screen, focused = true), inFront = listOf(social))
        assertEquals((5..12).toSet(), cards.inside())
    }

    @Config(sdk = [34], shadows = [WindowsWithCards::class, Layer::class, LayerChanges::class, HardwareBitmap::class])
    @Test fun `behind the shade a blocked app with a cover inside its window has the one below the shade too`() {
        opened(1, social)
        look(openWindow(1, screen, focused = true))
        look(fillsTheScreen())
        assertEquals(setOf(1), cards.inside())
        assertEquals("it can start again behind the shade, as a window without a cover", screen, belowSystem().single().bounds())
    }

    /**
     * The shade still takes every touch while it closes. Android lists only what gets any, and the window with the
     * focus: so the blocked half alone, without the other one and the divider.
     */
    @Test @Config(sdk = [26, 28, 31, 34]) fun `while the shade closes over a split screen the cover stays on the blocked half`() {
        for (id in listOf(90, 92)) for (upper in listOf(1, 2)) for (behind in listOf(200L, 4_000L, 60_000L)) {
            splitScreen(upper)
            val half = if (upper == 1) top else bottom
            fun shade(focused: Boolean) = system(id, screen, focused = focused)
            opened(id, "com.android.systemui")
            repeat(3) {
                look(shade(focused = true))
                repeat((behind / 200).toInt()) {
                    ShadowSystemClock.advanceBy(Duration.ofMillis(200))
                    look(shade(focused = true), inFront = splitInFront.first())
                }
                repeat(10) {
                    look(shade(focused = false), openWindow(1, half, focused = true))
                    assertEquals("after $behind ms", half.without(), covered())
                    ShadowSystemClock.advanceBy(Duration.ofMillis(200))
                }
                // Once it has gone the other half has as long as ever to come back.
                look(system(90, statusBar), openWindow(1, half, focused = true))
                assertEquals(half.without(statusBar), covered())
            }
            look(system(90, statusBar), openWindow(upper, top, focused = upper == 1), openWindow(3 - upper, bottom, focused = upper == 2), divider)
            assertEquals(half.without(statusBar), covered())
            startOver()
        }
        assertEquals(0, homes())
    }

    /** As on Android 10, where the blocked half stayed in sight behind the shade until it was closed. */
    @Test @Config(sdk = [26, 28, 31, 34]) fun `a shade that opens again before it has closed leaves no half uncovered`() {
        for (id in listOf(90, 92)) for (upper in listOf(1, 2)) for (inUse in listOf(1, 2)) {
            splitScreen(upper)
            val half = if (upper == 1) top else bottom
            fun behind() = repeat(20) {
                val below = if (id == 92) half.without(statusBar) else half.without()
                for (inFront in listOf(null) + splitInFront) {
                    look(fillsTheScreen(id), inFront = inFront)
                    assertEquals(below, covered())
                    assertTrue("nothing lies over its buttons", aboveAll().isEmpty())
                }
                ShadowSystemClock.advanceBy(Duration.ofMillis(200))
            }
            behind()
            repeat(3) {
                look(system(id, screen), openWindow(inUse, if (inUse == upper) top else bottom, focused = true))
                val free = if (id == 92 && inUse == 2) statusBar else Rect()
                assertEquals("window $inUse has the focus", half.without(free), covered())
                behind()
            }
            startOver()
        }
        assertEquals(0, homes())
    }

    @Test @Config(sdk = [26, 28, 31, 34]) fun `while the shade closes another app in front stays free`() {
        fun closing(vararg windows: AccessibilityWindowInfo) = look(system(92, screen), *windows)
        for ((app, area) in listOf(notes to screen, "example.mail" to top, "example.mail" to screen, home to screen, "com.android.phone" to screen)) {
            splitScreen(upper = 2)
            look(fillsTheScreen())
            ShadowSystemClock.advanceBy(Duration.ofSeconds(4))
            // The other half has grown, or something else has opened from the shade.
            val window = if (app == notes) 2 else 20
            if (window == 20) opened(window, app)
            closing(openWindow(window, area, focused = true))
            assertTrue(app, covers().isEmpty())
            look(fillsTheScreen())
            assertTrue("$app behind the shade", covers().isEmpty())
            startOver()
        }
    }

    @Test @Config(sdk = [26, 28, 31, 34]) fun `while the shade closes over a blocked app alone all of it is covered`() {
        fun closing(area: Rect) = look(system(92, screen), openWindow(1, area, focused = true))
        opened(1, social)
        look(openWindow(1, screen, focused = true))
        look(fillsTheScreen())
        ShadowSystemClock.advanceBy(Duration.ofSeconds(4))
        closing(screen)
        assertEquals(screen.without(), covered())
        startOver()

        // It took the whole screen behind the shade.
        splitScreen()
        look(fillsTheScreen())
        ShadowSystemClock.advanceBy(Duration.ofSeconds(4))
        closing(screen)
        assertEquals(screen.without(), covered())
        startOver()

        // The other half has gone for good.
        splitScreen()
        look(fillsTheScreen())
        ShadowSystemClock.advanceBy(Duration.ofSeconds(4))
        closing(top)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        look(openWindow(1, top, focused = true))
        assertEquals(500L, requireNotNull(look(openWindow(1, top, focused = true))).nextLook)
        ShadowSystemClock.advanceBy(Duration.ofMillis(500))
        look(openWindow(1, top, focused = true))
        assertEquals(screen.without(), covered())
    }

    /** Up to Android 10 the shade is the status bar, grown. Half open or not, it takes every touch. */
    @Test @Config(sdk = [26, 28, 34]) fun `a shade that closes and opens again leaves nothing uncovered`() {
        for (id in listOf(90, 92)) {
            opened(1, social)
            opened(90, "com.android.systemui")
            fun bar() = system(90, statusBar)
            // As when its notification opens the app: the shade is still there, and the home screen was below it.
            look(openWindow(99, screen, focused = true), bar())
            look(fillsTheScreen(id))
            assertTrue("nothing blocked is below it", views().isEmpty())
            opened(1, social)
            val app = arrayOf(openWindow(99, screen, layer = 1), openWindow(1, screen, layer = 2, focused = true), bar())
            look(*app)
            repeat(3) {
                assertEquals(screen.without(statusBar), covered())
                assertEquals(1, aboveAll().size)
                look(fillsTheScreen(id))
                assertEquals(1, belowSystem().size)
                assertEquals(1, covers().size)
                assertEquals(screen.without(statusBar).takeIf { id == 92 } ?: screen.without(), covered())
                // The shade has gone, but the app is not back yet.
                look(bar())
                look(fillsTheScreen(id))
                assertEquals(1, belowSystem().size)
                look(*app)
            }
            startOver()
        }
        assertEquals(0, homes())
    }

    @Test @Config(sdk = [26, 28, 34]) fun `the shade over the home screen or an allowed app stays free after a block`() {
        for (app in listOf(home, notes)) {
            opened(1, social)
            look(openWindow(1, screen, focused = true))
            look(fillsTheScreen())
            assertEquals(1, belowSystem().size)
            opened(20, app)
            look(openWindow(20, screen, focused = true))
            repeat(5) {
                assertFalse(requireNotNull(look(fillsTheScreen())).askUsage)
                assertTrue(app, views().isEmpty())
                ShadowSystemClock.advanceBy(Duration.ofMillis(200))
            }
            startOver()
        }
    }

    @Test @Config(sdk = [26, 28, 34]) fun `a call pop-up over the open shade stays free`() {
        val popUp = Rect(10, 30, 390, 130)
        splitScreen()
        look(fillsTheScreen())
        assertEquals(1, belowSystem().size)
        enforcer.callStarts()
        assertTrue(covers().isEmpty())
        opened(93, "com.android.systemui")
        repeat(5) {
            look(system(93, popUp), fillsTheScreen(), inFront = listOf(social).takeIf { _ -> it > 2 })
            assertTrue(covers().isEmpty())
            ShadowSystemClock.advanceBy(Duration.ofMillis(200))
        }
        look(system(93, popUp), openWindow(1, top, focused = true), openWindow(2, bottom), divider)
        assertEquals("the shade is closed", top.without(popUp), covered())
    }

    @Test @Config(sdk = [26, 28, 34]) fun `a cover below the shade goes with the first sign of anything else`() {
        fun below(): View {
            splitScreen()
            look(fillsTheScreen())
            return belowSystem().single()
        }
        for (app in listOf(home, "example.mail", "example.emergency")) {
            below()
            opened(20, app)
            look(fillsTheScreen())
            assertTrue("$app reports itself", covers().isEmpty())
            ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
            look(fillsTheScreen())
            assertTrue("$app is still there", covers().isEmpty())
            startOver()

            below()
            look(openWindow(20, screen, focused = true))
            assertTrue("$app is listed", covers().isEmpty())
            startOver()

            below()
            ShadowSystemClock.advanceBy(Duration.ofMillis(200))
            assertTrue(requireNotNull(look(fillsTheScreen())).askUsage)
            val named = look(fillsTheScreen(), inFront = listOf(app))
            assertTrue("usage events name $app", covers().isEmpty())
            assertTrue("nobody sees it behind the shade", named?.noApp == true)
            startOver()
        }
        for (app in listOf("com.android.phone", "com.google.android.apps.safetyhub")) {
            below()
            opened(20, app)
            assertTrue("$app does not wait for a look", covers().isEmpty())
            repeat(5) {
                look(fillsTheScreen())
                assertTrue(covers().isEmpty())
                ShadowSystemClock.advanceBy(Duration.ofMillis(200))
            }
            startOver()
        }
        // A call can still come, even if the list had the blocked app once more.
        for (ring in listOf(true, false)) {
            splitScreen()
            if (ring) enforcer.callStarts() else opened(20, "com.android.phone")
            look(system(90, statusBar), openWindow(1, top, focused = true), openWindow(2, bottom), divider)
            look(fillsTheScreen(90))
            assertTrue("not even one that waits", views().isEmpty())
            ShadowSystemClock.advanceBy(Duration.ofMillis(500))
            look(fillsTheScreen(90))
            assertEquals("after a ring nothing has opened", if (ring) 1 else 0, belowSystem().size)
            startOver()
        }

        below()
        enforcer.callStarts()
        assertTrue("a ring", covers().isEmpty())
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        look(fillsTheScreen())
        assertTrue("it may be ringing there", covers().isEmpty())

        below()
        look(fillsTheScreen(), locked = true)
        assertTrue("the lock screen", covers().isEmpty())

        below()
        RuntimeEnvironment.setQualifiers("+land")
        look(fillsTheScreen())
        assertTrue("the display has turned", covers().isEmpty())
        assertEquals(0, homes())
    }

    /** It opens often, and asking five times a second costs battery. */
    @Test fun `behind the shade nothing happens unless a blocked app was there`() {
        opened(2, notes)
        for (visited in listOf(false, true)) {
            if (visited) {
                opened(1, social)
                visiting = social
                look(openWindow(1, screen, focused = true))
            } else look(openWindow(2, screen, focused = true))
            repeat(3) {
                val look = requireNotNull(look(fillsTheScreen()))
                assertTrue(!look.askUsage && look.nextLook > 1_000)
                ShadowSystemClock.advanceBy(Duration.ofMillis(200))
            }
            assertTrue(views().isEmpty())
        }
    }

    /** It can be an alarm, and our overlay would lie above it. */
    @Test fun `below another app's window that fills the screen nothing is put up`() {
        splitScreen()
        look(system(92, screen, focused = true))
        assertTrue("nobody knows yet whose it is", views().isEmpty())
        look(fillsTheScreen(app = "example.overlay"))
        assertTrue(views().isEmpty())
        look(fillsTheScreen())
        assertEquals(1, belowSystem().size)
    }

    private val crashed = "com.android.server.am.AppErrorDialog"
    /** A dialog with the focus. The list ends there. */
    private fun dialogBy(app: String, kind: String?, id: Int = 91): AccessibilityWindowInfo {
        service.get().onAccessibilityEvent(windowEvent(id, app, kind))
        return system(id, dialog, focused = true)
    }

    /** It has round corners and a margin, where the app would show. HOME is no way out while it has the focus. */
    @Test @Config(sdk = [29, 34]) fun `below Android's dialog about a crash a blocked app is covered there too`() {
        for ((id, kind) in listOf(91 to crashed, 92 to "com.android.server.am.AppNotRespondingDialog")) {
            // The app was there first, alone or beside another one, or it opens below the dialog.
            for (place in listOf(screen, top, null)) {
                opened(1, social)
                if (place == top) opened(2, notes)
                when (place) {
                    screen -> look(openWindow(1, screen, focused = true))
                    top -> look(openWindow(1, top, focused = true), openWindow(2, bottom), divider)
                    else -> look(openWindow(2, screen, focused = true))
                }
                assertTrue("never in advance", belowSystem().isEmpty())
                val window = dialogBy("android", kind, id)
                look(window)
                ShadowSystemClock.advanceBy(Duration.ofMillis(200))
                look(window)
                val inFront = if (place == top) listOf(social, notes) else listOf(social)
                repeat(5) {
                    look(window, inFront = inFront)
                    val low = belowSystem().single()
                    assertEquals(place ?: screen, low.bounds())
                    val out = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    assertEquals(out, low.window().flags and out)
                    assertTrue("its buttons stay free", aboveAll().none { Rect.intersects(it.bounds(), dialog) })
                    ShadowSystemClock.advanceBy(Duration.ofMillis(200))
                }
                look(openWindow(1, place ?: screen, focused = true))
                assertTrue("the dialog is closed", belowSystem().isEmpty())
                assertEquals(1, aboveAll().size)
                startOver()
            }
        }
    }

    /** What an allowed app, the home screen or a call shows there has to be free, as soon as it reports itself. */
    @Test @Config(sdk = [29, 34]) fun `a cover below the crash dialog goes with the first sign of anything else`() {
        fun below(): AccessibilityWindowInfo {
            opened(1, social)
            look(openWindow(1, screen, focused = true))
            return dialogBy("android", crashed).also {
                look(it)
                assertEquals(1, belowSystem().size)
            }
        }
        for (next in listOf(home, notes, "com.google.android.permissioncontroller")) {
            val window = below()
            opened(20, next)
            look(window)
            assertTrue(next, covers().isEmpty())
            startOver()
        }
        for (phone in listOf("com.android.phone", "com.google.android.dialer")) {
            val window = below()
            opened(20, phone)
            assertTrue("$phone does not wait for a look", covers().isEmpty())
            repeat(5) {
                look(window, inFront = listOf(social).takeIf { _ -> it == 4 })
                if (it < 4) assertTrue(phone, covers().isEmpty())
                ShadowSystemClock.advanceBy(Duration.ofMillis(100))
            }
            startOver()
        }
        val window = below()
        enforcer.callStarts()
        assertTrue("a ring", covers().isEmpty())
        look(window)
        assertTrue(covers().isEmpty())
        startOver()

        opened(2, notes)
        look(openWindow(2, screen, focused = true))
        look(dialogBy("android", crashed))
        assertTrue("an allowed app", views().isEmpty())
        val question = openWindow(20, dialog, focused = true, layer = 9)
        opened(20, "com.google.android.permissioncontroller")
        look(question, openWindow(1, screen, layer = 1))
        assertTrue("a question lies in the same layer as the app", belowSystem().isEmpty())
        assertEquals(0, homes())
    }

    /** Our overlay would lie above some of these, and nothing in the list tells. */
    @Test @Config(sdk = [28, 29, 34]) fun `below any other system dialog nothing but the covers around it is put up`() {
        val others = listOf(
            "android" to null, "android" to "android.app.AlertDialog",
            "android" to "com.android.server.policy.GlobalActions\$ActionsDialog",
            "com.android.systemui" to "com.android.systemui.globalactions.GlobalActionsDialogLite\$ActionsDialogLite",
            "com.android.systemui" to "com.android.systemui.volume.VolumeDialogImpl\$CustomDialog",
            "com.android.systemui" to crashed, "example.overlay" to crashed
        ) + listOf("android" to crashed).filter { Build.VERSION.SDK_INT < Build.VERSION_CODES.Q }
        for ((i, other) in others.withIndex()) {
            val (app, kind) = other
            opened(1, social)
            look(openWindow(1, screen, focused = true))
            // A crash dialog that was there before changes nothing.
            if (i % 2 == 0) look(dialogBy("android", crashed, id = 80))
            val window = dialogBy(app, kind, id = 100 + i)
            look(window)
            ShadowSystemClock.advanceBy(Duration.ofMillis(200))
            look(window)
            look(window, inFront = listOf(social))
            assertTrue("$app $kind", belowSystem().isEmpty())
            assertEquals(screen.without(dialog), covered())
            startOver()
        }
        val keyboard = openWindow(7, bottom, AccessibilityWindowInfo.TYPE_INPUT_METHOD, layer = 7)
        opened(1, social)
        opened(7, "example.keyboard")
        look(openWindow(1, screen, focused = true), keyboard)
        assertTrue(belowSystem().isEmpty())
        assertTrue(aboveAll().none { Rect.intersects(it.bounds(), bottom) })
    }

    @Test fun `there is no cover below the shade on a phone that may not stand it, or without the permission`() {
        fun none(why: String) {
            splitScreen()
            look(fillsTheScreen())
            assertTrue(why, views().isEmpty())
            look(dialogBy("android", crashed))
            assertTrue(why, belowSystem().isEmpty())
            startOver()
        }
        for (field in listOf("MANUFACTURER", "BRAND")) for (maker in listOf("samsung", "Xiaomi", "Redmi", "POCO")) {
            val before = ReflectionHelpers.getStaticField<String>(Build::class.java, field)
            ReflectionHelpers.setStaticField(Build::class.java, field, maker)
            try {
                none(maker)
            } finally {
                ReflectionHelpers.setStaticField(Build::class.java, field, before)
            }
        }
        ShadowSettings.setCanDrawOverlays(false)
        none("no permission")
    }

    @Test fun `another app's window that takes every touch leaves a split screen covered where it was`() {
        splitScreen()
        opened(93, "example.overlay")
        look(system(90, statusBar), system(93, dialog, focused = true))
        assertEquals(top.without(statusBar, dialog), covered())
        ShadowSystemClock.advanceBy(Duration.ofMillis(200))
        look(system(90, statusBar), system(93, dialog, focused = true), inFront = splitInFront.last())
        assertEquals(top.without(statusBar, dialog), covered())
    }

    @Test fun `the notification shade, the power menu and the lock screen are left alone`() {
        opened(90, "com.android.systemui")
        for (id in listOf(90, 95)) for (locked in listOf(false, true)) {
            repeat(3) {
                val look = requireNotNull(look(system(id, screen, focused = true), locked = locked, inFront = listOf(social)))
                assertFalse("asking costs battery", look.askUsage)
                assertTrue(look.blocked.isEmpty())
                ShadowSystemClock.advanceBy(Duration.ofMillis(200))
            }
        }
        val bar = arrayOf(system(90, statusBar))
        repeat(3) {
            assertFalse(requireNotNull(look(*bar, locked = true, inFront = listOf(social))).askUsage)
            ShadowSystemClock.advanceBy(Duration.ofMillis(200))
        }
        assertTrue(covers().isEmpty())
        assertEquals(0, homes())
    }

    /** It may let a video show through. It may also be an alarm, so only HOME answers it. */
    @Test fun `a window that an app floats over everything does not hide a blocked app from us`() {
        opened(92, "example.overlay")
        look(system(92, screen, focused = true))
        ShadowSystemClock.advanceBy(Duration.ofMillis(200))
        assertTrue(requireNotNull(look(system(92, screen, focused = true))).askUsage)
        assertTrue(requireNotNull(look(system(92, screen, focused = true), inFront = listOf(social))).sentHome)
        assertTrue(covers().isEmpty())
        assertFalse(requireNotNull(look(system(92, screen, focused = true), inFront = listOf(home))).blocked.isNotEmpty())
    }

    private val allButAStrip = Rect(0, 0, 400, 760)
    private val strip = Rect(0, 760, 400, 800)

    /** Android lists no app below it. What we may cover is a strip at the edge, and that hides nothing. */
    @Test fun `below a window that an app floats over most of the screen the first HOME goes at once`() {
        opened(93, "example.overlay")
        val window = system(93, allButAStrip, focused = true)
        val audio = app.getSystemService(AudioManager::class.java)
        fun openBelow(vararg inFront: String): WindowEnforcer.Look {
            startOver(next = {})
            look(window)
            ShadowSystemClock.advanceBy(Duration.ofMillis(200))
            assertTrue(requireNotNull(look(window)).askUsage)
            return requireNotNull(look(window, inFront = inFront.toList()))
        }
        assertTrue(openBelow(social).sentHome)
        assertEquals(strip, covers().single().bounds())
        for (next in listOf(listOf(notes), listOf(social, notes), listOf("com.android.phone"), listOf(home))) {
            val look = openBelow(*next.toTypedArray())
            assertFalse("$next", look.sentHome)
            assertTrue("$next", covers().isEmpty() && look.blocked.isEmpty())
        }
        audio.mode = AudioManager.MODE_IN_CALL
        assertFalse(openBelow(social).sentHome)
        audio.mode = AudioManager.MODE_NORMAL
        assertEquals(1, homes())
    }

    @Test fun `over an app that is listed only a large floating window keeps its cover from being enough`() {
        opened(1, social)
        opened(3, notes)
        opened(93, "example.overlay")
        for ((height, goes) in listOf(60 to false, 199 to false, 200 to true, 760 to true)) {
            startOver(next = {})
            val windows = arrayOf(system(93, Rect(0, 0, 400, height)), openWindow(1, screen, focused = true))
            assertEquals("$height", goes, requireNotNull(look(*windows)).sentHome)
            assertEquals(Rect(0, height, 400, 800), covers().single().bounds())
            if (!goes) assertFalse("$height", quiet(*windows).sentHome)
        }
        startOver(next = {})
        val look = requireNotNull(look(system(93, allButAStrip), openWindow(3, screen, focused = true)))
        assertTrue(covers().isEmpty() && !look.sentHome && look.blocked.isEmpty())
    }

    /** An allowed app can bring such a window along, and is not listed either. HOME would close it. */
    @Test fun `below a large floating window a last place is not enough for HOME`() {
        opened(1, social)
        opened(93, "example.overlay")
        val window = system(93, allButAStrip, focused = true)
        for (next in listOf(social, notes)) {
            startOver(next = {})
            look(openWindow(1, screen, focused = true))
            val look = requireNotNull(look(window))
            assertFalse(look.sentHome || look.askUsage)
            assertEquals(strip, covers().single().bounds())
            ShadowSystemClock.advanceBy(Duration.ofMillis(200))
            assertTrue(requireNotNull(look(window)).askUsage)
            assertEquals(next == social, requireNotNull(look(window, inFront = listOf(next))).sentHome)
        }
        assertEquals(1, homes())
    }

    @Test fun `an app that is opened again below a large floating window goes Home again`() {
        opened(2, home)
        opened(93, "example.overlay")
        for (window in listOf(system(93, allButAStrip, focused = true), system(93, screen, focused = true))) {
            startOver(next = {})
            look(window)
            ShadowSystemClock.advanceBy(Duration.ofMillis(200))
            repeat(4) { round ->
                opened(1, social)
                assertTrue("$round", requireNotNull(look(window, inFront = listOf(social))).sentHome)
                look(window, inFront = emptyList())
                assertFalse("HOME is still at work", requireNotNull(look(window, inFront = listOf(social))).sentHome)
                opened(2, home)
                ShadowSystemClock.advanceBy(Duration.ofMillis(300))
                look(window, inFront = listOf(home))
                ShadowSystemClock.advanceBy(Duration.ofMillis(300))
            }
        }
    }

    /** After our HOME, whatever opens below the window is not listed either. Another HOME would close it. */
    @Test fun `below a large floating window no second HOME meets what opens after the first`() {
        opened(93, "example.overlay")
        val window = system(93, allButAStrip, focused = true)
        for (first in listOf(openWindow(1, screen, focused = true), window)) {
            for (next in listOf("com.android.phone", notes)) {
                startOver(next = {})
                opened(1, social)
                look(first)
                look(window)
                ShadowSystemClock.advanceBy(Duration.ofMillis(200))
                val before = homes()
                assertTrue(requireNotNull(look(window, inFront = listOf(social))).sentHome)
                opened(2, home)
                ShadowSystemClock.advanceBy(Duration.ofMillis(300))
                look(window, inFront = listOf(home))
                // Nothing is in front until the next one has started, and it reports its window last.
                for (inFront in listOf(emptyList(), listOf(next), emptyList(), listOf(next))) {
                    assertTrue("$next $inFront", requireNotNull(look(window, inFront = inFront)).blocked.isEmpty())
                    ShadowSystemClock.advanceBy(Duration.ofMillis(600))
                }
                opened(3, next)
                look(window, inFront = listOf(next))
                assertTrue(covers().isEmpty())
                assertEquals("$next", before + 1, homes())
            }
        }
    }

    @Test fun `below a large floating window late usage events bring no second HOME before the first had its time`() {
        opened(93, "example.overlay")
        val window = system(93, allButAStrip, focused = true)
        startOver(next = {})
        look(window)
        ShadowSystemClock.advanceBy(Duration.ofMillis(200))
        assertTrue(requireNotNull(look(window, inFront = listOf(social))).sentHome)
        for (wait in listOf(0L, 500, 499)) {
            ShadowSystemClock.advanceBy(Duration.ofMillis(wait))
            for (inFront in listOf(listOf(social), emptyList(), listOf(social, home))) look(window, inFront = inFront)
            assertEquals("after $wait ms more", 1, homes())
        }
        look(window, inFront = listOf(social))
        ShadowSystemClock.advanceBy(Duration.ofMillis(1_000))
        look(window, inFront = listOf(social))
        assertEquals("it did not work", 2, homes())
    }

    /** HOME may close what floats there. So it waits until usage events have settled, wherever the app was before. */
    @Test fun `below a floating window that fills the screen a last place is not enough for HOME`() {
        opened(1, social)
        opened(92, "example.overlay")
        look(openWindow(1, screen, focused = true))
        val look = requireNotNull(look(system(92, screen, focused = true)))
        assertFalse(look.sentHome || look.askUsage)
        assertEquals(200L, look.nextLook)
        ShadowSystemClock.advanceBy(Duration.ofMillis(200))
        assertTrue(requireNotNull(look(system(92, screen, focused = true), inFront = listOf(social))).sentHome)
    }

    /** A window without the focus takes the touches too. The notification shade always has the focus. */
    @Test fun `a full-screen window without a name or the focus does not hide a blocked app from us`() {
        opened(90, "com.android.systemui")
        val belowTheBar = Rect(0, statusBar.bottom, screen.right, screen.bottom)
        for ((id, bounds) in listOf(92 to screen, 93 to belowTheBar)) {
            val windows = arrayOf(system(id, bounds), system(90, statusBar))
            look(*windows)
            ShadowSystemClock.advanceBy(Duration.ofMillis(200))
            assertTrue(requireNotNull(look(*windows)).askUsage)
            look(*windows, inFront = listOf(social))
            assertFalse(covers().isEmpty())
            ShadowSystemClock.advanceBy(Duration.ofMillis(1_000))
            assertTrue(requireNotNull(look(*windows, inFront = listOf(social))).sentHome)
            requireNotNull(look(*windows, inFront = listOf(home)))
            look(openWindow(3, screen))
        }
        assertEquals(2, homes())
    }

    @Test fun `when the list catches up, the same HOME and the same cover count`() {
        opened(90, "com.android.systemui")
        look(system(90, statusBar))
        ShadowSystemClock.advanceBy(Duration.ofMillis(200))
        look(system(90, statusBar), inFront = listOf(social))
        val cover = covers().single()
        ShadowSystemClock.advanceBy(Duration.ofMillis(1_000))
        assertTrue(requireNotNull(look(system(90, statusBar), inFront = listOf(social))).sentHome)
        opened(1, social)
        ShadowSystemClock.advanceBy(Duration.ofMillis(100))
        val look = requireNotNull(look(system(90, statusBar), openWindow(1, screen, focused = true)))
        assertFalse(look.sentHome || look.askUsage)
        assertEquals(1, homes())
        assertSame(cover, covers().single())
    }

    @Test fun `split screen covers one half with words and follows the divider`() {
        opened(1, social)
        opened(2, notes)
        val look = requireNotNull(look(openWindow(1, top), openWindow(2, bottom, focused = true)))
        assertTrue(look.applied && look.otherApp && !look.sentHome)
        assertEquals(0, homes())
        val cover = covers().single()
        assertEquals(top, cover.bounds())
        assertTrue("words take time to draw, so the plain cover goes up first", cover.panels().isEmpty())
        main.idleFor(Duration.ofSeconds(1))
        val panel = cover.panels().single()

        val larger = Rect(0, 0, 400, 500)
        look(openWindow(1, larger), openWindow(2, Rect(0, 510, 400, 800)))
        assertSame(cover, covers().single())
        assertSame(panel, cover.panels().single())
        assertEquals(larger, cover.bounds())

        look(openWindow(1, Rect(0, 0, 400, 100)), openWindow(2, Rect(0, 110, 400, 800)))
        assertFalse("no room for words", panel.isVisible)
        look(openWindow(1, top), openWindow(2, bottom, focused = true))
        main.idleFor(Duration.ofMillis(300))
        assertTrue(panel.isVisible)
    }

    @Test @Config(sdk = [26, 27]) fun `on Android 8 the cover is there before the app has slid into split screen`() {
        opened(1, social)
        opened(2, notes)
        val divider = openWindow(6, Rect(0, 395, 400, 405), AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER, layer = 3)
        fun sliding(by: Int) = openWindow(1, Rect(bottom).apply { offset(0, by) }, focused = true, layer = 1)
        look(sliding(450), openWindow(2, top, layer = 2), divider)
        val cover = covers().single()
        assertEquals(bottom, cover.bounds())
        for (by in listOf(200, 0)) {
            look(sliding(by), openWindow(2, top, layer = 2), divider)
            assertSame(cover, covers().single())
            assertEquals(bottom, cover.bounds())
        }
    }

    /** Two windows would leave a gap: the first is gone before the second has drawn. */
    @Test fun `one window covers a blocked app from full screen into split screen`() {
        opened(1, social)
        opened(2, notes)
        look(openWindow(1, screen))
        val cover = covers().single()
        look(openWindow(1, top), openWindow(2, bottom, focused = true))
        assertSame(cover, covers().single())
        assertEquals(top, cover.bounds())
        main.idleFor(Duration.ofSeconds(1))
        assertEquals(1, cover.panels().size)
    }

    @Test fun `split screen is never sent Home, even before an allowed app is picked`() {
        opened(1, social)
        opened(2, home)
        val divider = openWindow(3, Rect(0, 385, 400, 415), AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER)
        look(openWindow(1, top), openWindow(2, bottom), divider)
        assertEquals(0, homes())
        val (cover, edge) = covers()
        assertEquals(385, cover.bounds().bottom)
        assertEquals(Rect(0, 385, 400, top.bottom), edge.bounds())
        fun View.takesTouches() =
            (layoutParams as WindowManager.LayoutParams).flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE == 0
        assertTrue(cover.takesTouches())
        assertFalse("the divider must stay movable", edge.takesTouches())
        main.idleFor(Duration.ofSeconds(1))
        assertTrue(edge.panels().isEmpty())
    }

    /** On the Android 17 emulator, words that came at the same moment kept a cover over the emergency dialer for 0.76 seconds. */
    @Test fun `a cover says nothing new while another app is opening`() {
        opened(1, social)
        opened(2, notes)
        fun View.says() = panels().any { it.isVisible }
        fun words(after: Long, vararg windows: AccessibilityWindowInfo): Boolean {
            look(*windows)
            main.idleFor(Duration.ofMillis(after - 50))
            assertFalse("not yet", covers().single().says())
            main.idleFor(Duration.ofMillis(50))
            return covers().single().says()
        }
        val split = arrayOf(openWindow(1, top), openWindow(2, bottom, focused = true))
        assertTrue("once nothing has changed for a moment", words(after = 300, *split))
        val moved = arrayOf(openWindow(1, Rect(0, 0, 400, 380)), openWindow(2, bottom, focused = true))
        look(*moved)
        assertTrue("words that are there stay", covers().single().says())
        val panel = covers().single().panels().single()
        assertFalse("but the picture waits", panel.calm)
        main.idleFor(Duration.ofMillis(300))
        assertTrue(panel.calm)

        enforcer.clear()
        look(openWindow(1, screen, focused = true))
        main.idleFor(Duration.ofMillis(1_400))
        look(openWindow(1, screen))
        main.idleFor(Duration.ofMillis(100))
        look(openWindow(1, screen))
        main.idleFor(Duration.ofMillis(1_300))
        assertFalse("they are due, but something has taken the focus and is not there yet", covers().single().says())
        main.idleFor(Duration.ofMillis(100))
        assertTrue("it never came", covers().single().says())

        enforcer.clear()
        repeat(16) { round ->
            look(openWindow(1, Rect(0, 0, 400, 380 - round % 2)), openWindow(2, bottom, focused = true))
            assertFalse("round $round", round < 14 && covers().single().says())
            main.idleFor(Duration.ofMillis(200))
        }
        look(openWindow(1, Rect(0, 0, 400, 380)), openWindow(2, bottom, focused = true))
        assertTrue("some windows never rest", covers().single().says())
    }

    /** The pop-up lies below our covers until one of them has made room, and that waits for the same thread as the words. */
    @Test fun `after a ring a cover says nothing until the pop-up of the call is there`() {
        opened(1, social)
        opened(2, notes)
        opened(91, "com.android.systemui")
        fun saying() = covers().flatMap { it.panels() }.count { it.isVisible }
        val split = arrayOf(openWindow(1, top), openWindow(2, bottom, focused = true))
        fun rings() {
            look(*split)
            main.idleFor(Duration.ofSeconds(1))
            assertEquals(1, saying())
            enforcer.callStarts()
            look(*split)
            main.idleFor(Duration.ofMillis(300))
            look(*split)
            assertEquals("covered again", 1, covers().size)
        }
        rings()
        look(openWindow(1, Rect(0, 0, 400, 380)), openWindow(2, bottom, focused = true))
        main.idleFor(Duration.ofMillis(900))
        assertEquals("something has changed, but the call has no pop-up yet", 0, saying())
        val call = system(91, Rect(0, 0, 400, 80))
        look(*split, call)
        main.idleFor(Duration.ofMillis(250))
        assertEquals(0, saying())
        main.idleFor(Duration.ofMillis(50))
        assertEquals(1, saying())

        rings()
        main.idleFor(Duration.ofMillis(1_600))
        assertEquals(0, saying())
        main.idleFor(Duration.ofMillis(100))
        assertEquals("it never came", 1, saying())
    }

    @Test fun `from the first event of a phone app on a cover says nothing until that has come`() {
        opened(1, social)
        opened(2, notes)
        fun panel() = covers().single().panels().singleOrNull { it.isVisible }
        val split = arrayOf(openWindow(1, bottom), openWindow(2, top, focused = true))
        look(*split)
        main.idleFor(Duration.ofSeconds(1))
        assertNotNull(panel())

        opened(20, "com.android.phone")
        look(*split)
        main.idleFor(Duration.ofMillis(500))
        look(*split)
        main.idleFor(Duration.ofMillis(900))
        assertNull("covered again, but the list may still be behind", panel())
        main.idleFor(Duration.ofMillis(100))
        assertNotNull("it never came", panel())

        ShadowSystemClock.advanceBy(Duration.ofSeconds(10))
        opened(21, "com.android.phone")
        look(openWindow(21, screen, focused = true))
        assertTrue(covers().isEmpty())
        look(*split)
        main.idleFor(Duration.ofMillis(250))
        assertNull(panel())
        main.idleFor(Duration.ofMillis(100))
        assertNotNull("it has gone again", panel())

        // One more dialog of a phone app in the other half leaves the cover up.
        val besidePhone = arrayOf(openWindow(1, bottom), openWindow(21, top, focused = true))
        look(*besidePhone)
        main.idleFor(Duration.ofSeconds(1))
        assertTrue(requireNotNull(panel()).calm)
        opened(22, "com.android.phone")
        look(*besidePhone)
        assertFalse("its picture stops, because this may be a call", requireNotNull(panel()).calm)
        main.idleFor(Duration.ofMillis(1_500))
        assertTrue(requireNotNull(panel()).calm)
    }

    private fun View.panels() = (this as ViewGroup).children.filterIsInstance<BlockerPanel>().toList()

    @Test fun `a cover too small for words shows the lock and takes touches`() {
        opened(1, notes)
        opened(2, social)
        look(openWindow(1, screen), openWindow(2, Rect(100, 100, 300, 220)))
        val view = covers().single()
        assertTrue(view is CoverView)
        val params = view.layoutParams as WindowManager.LayoutParams
        assertEquals(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, params.type)
        assertEquals(0, params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        assertTrue(params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
        assertTrue(view.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 0, 0, 5f, 5f, 0)))
    }

    @Test fun `an allowed window on top splits the cover and later rejoins it`() {
        opened(1, social)
        opened(2, notes)
        look(openWindow(1, screen), openWindow(2, Rect(100, 200, 300, 400)))
        assertEquals(4, covers().size)
        look(openWindow(1, top), openWindow(2, bottom))
        assertEquals(listOf(top), covers().map { it.bounds() })
    }

    /** Our covers lie above all of these, so a cover that stays up has to leave them their place. */
    @Test fun `a cover that stays up keeps off a call pop-up, the power menu and the three-button bar`() {
        opened(1, social)
        for (id in 90..92) opened(id, "com.android.systemui")
        val buttons = Rect(0, 752, 400, 800)
        val call = Rect(8, 24, 392, 160)
        fun shown(vararg above: AccessibilityWindowInfo): List<Rect> {
            look(openWindow(1, screen, focused = above.none { it.isFocused }), system(90, buttons), *above)
            return covers().map { it.bounds() }
        }
        quiet(openWindow(1, screen, focused = true), system(90, buttons))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        look(openWindow(1, screen, focused = true), system(90, buttons), inFront = emptyList())
        val free = Rect(0, 0, 400, 752)
        assertEquals("nothing proves that HOME did not help, so this one stays", listOf(free), shown())
        assertEquals(1, homes())

        val around = shown(system(91, call))
        assertTrue("$around", around.none { Rect.intersects(it, call) || Rect.intersects(it, buttons) })
        assertEquals("all of the rest is still covered", 400 * 752 - 384 * 136, around.sumOf { it.width() * it.height() })
        assertEquals(listOf(free), shown())
        assertEquals(emptyList<Rect>(), shown(system(92, screen, focused = true)))
        assertEquals(listOf(free), shown())
        assertEquals("HOME would close what was opened meanwhile", 1, homes())
    }

    @Test fun `a covered half of a split screen keeps off a call pop-up, the power menu and the three-button bar`() {
        opened(1, social)
        opened(2, notes)
        for (id in 90..92) opened(id, "com.android.systemui")
        val buttons = Rect(0, 752, 400, 800)
        val call = Rect(8, 24, 392, 160)
        fun shown(upper: Int, vararg above: AccessibilityWindowInfo): List<Rect> {
            look(openWindow(upper, top), openWindow(3 - upper, bottom), system(90, buttons), *above)
            return covers().map { it.bounds() }
        }
        assertEquals(listOf(top), shown(upper = 1))
        assertTrue(shown(upper = 1, system(91, call)).none { Rect.intersects(it, call) })
        assertEquals(emptyList<Rect>(), shown(upper = 1, system(92, screen, focused = true)))
        val lower = Rect(0, 405, 400, 752)
        assertEquals(listOf(lower), shown(upper = 2))
        assertEquals("nowhere near it", listOf(lower), shown(upper = 2, system(91, call)))
        assertEquals(0, homes())
    }

    /** On Android 14 the list can be 450 ms behind, and a call may not wait that long. */
    @Test fun `a phone app that opens takes the cover down before the list has it, on the lock screen too`() {
        dialers = setOf("example.phone")
        var id = 10
        for (phone in listOf("com.android.phone", "com.android.incallui", "example.phone")) for (locked in listOf(false, true)) {
            val blocked = id++
            val call = id++
            opened(blocked, social)
            look(openWindow(blocked, screen, focused = true), locked = locked)
            assertEquals(1, covers().size)
            val homes = homes()

            opened(call, phone)
            assertTrue("at once, without a look", covers().isEmpty())
            repeat(4) {
                // The list still has the blocked app in front.
                val look = requireNotNull(look(openWindow(blocked, screen, focused = true), locked = locked))
                assertTrue(covers().isEmpty())
                assertTrue("no card over a call", look.otherApp && look.blocked.isEmpty() && look.nextLook <= 500)
                assertEquals("only a cover that stays is kept ready", if (locked) 1 else 0, views().size)
                ShadowSystemClock.advanceBy(Duration.ofMillis(100))
            }
            look(openWindow(call, screen, layer = 1), openWindow(blocked, screen, focused = true, layer = 2), locked = locked)
            assertTrue("the call has yet to come to the front", covers().isEmpty())
            val inFront = look(openWindow(call, screen, focused = true, layer = 1), openWindow(blocked, screen, layer = 2), locked = locked)
            assertTrue("the blocked app is only sliding away above it", covers().isEmpty())
            assertFalse("nothing left to ask", requireNotNull(inFront).askUsage)
            assertEquals("HOME would close the call", homes, homes())

            look(openWindow(blocked, screen, focused = true), locked = locked)
            assertEquals("back to the blocked app", 1, covers().size)
            enforcer.clear()
        }
    }

    @Test fun `a phone app that never comes to the front holds the cover off for half a second at most`() {
        opened(1, social)
        look(openWindow(1, screen, focused = true))
        opened(2, "com.android.phone")
        enforcer.callStarts()
        assertEquals(500, requireNotNull(look(openWindow(1, screen, focused = true))).nextLook)
        ShadowSystemClock.advanceBy(Duration.ofMillis(500))
        assertEquals(listOf(social), requireNotNull(look(openWindow(1, screen, focused = true))).blocked)
        assertEquals(1, covers().size)

        // Our main thread was busy, and the person has left the phone app again meanwhile.
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        val late = windowEvent(3, "com.android.phone")
        ShadowSystemClock.advanceBy(Duration.ofMillis(600))
        service.get().onAccessibilityEvent(late)
        assertEquals(1, covers().size)
        look(openWindow(1, screen, focused = true))
        assertEquals(1, covers().size)

        // Its window next to the blocked one reports something, such as a new number on the keypad.
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        val split = arrayOf(openWindow(2, top, focused = true), openWindow(1, bottom))
        look(*split)
        opened(2, "com.android.phone")
        assertEquals(listOf(bottom), covers().map { it.bounds() })
        look(*split)
        assertEquals(listOf(bottom), covers().map { it.bounds() })
    }

    /** As on Android 12, where a cover lay over the emergency dialer a second after it was opened from the power menu. */
    @Test @Config(sdk = [28, 31]) fun `no cover comes back over a phone app that the list does not have yet`() {
        opened(1, social)
        opened(2, notes)
        opened(3, "com.android.phone")
        val split = arrayOf(openWindow(2, top, focused = true), openWindow(1, bottom))
        val besidePhone = arrayOf(openWindow(3, top, focused = true), openWindow(1, bottom))
        /** When the blocked half was covered, looking whenever the enforcer asks for it, while the list stays behind. */
        fun covered(
            list: Array<AccessibilityWindowInfo>, starts: () -> Unit, later: Array<AccessibilityWindowInfo> = list,
            inFront: (at: Long) -> List<String>
        ): List<LongRange> {
            enforcer.clear()
            ShadowSystemClock.advanceBy(Duration.ofSeconds(20))
            look(*list)
            assertEquals(listOf(bottom), covers().map { it.bounds() })
            val began = SystemClock.elapsedRealtime()
            fun at() = SystemClock.elapsedRealtime() - began
            starts()
            assertTrue("at once, without a look", covers().isEmpty())
            val stretches = mutableListOf<LongRange>()
            var asked = false
            while (at() < 2_000) {
                val look = requireNotNull(look(*(if (at() < 400) list else later), inFront = inFront(at()).takeIf { asked }))
                asked = look.askUsage
                val from = at()
                ShadowSystemClock.advanceBy(Duration.ofMillis(minOf(look.nextLook, 2_000 - from)))
                if (covers().isEmpty()) continue
                stretches += (if (stretches.lastOrNull()?.last == from) stretches.removeAt(stretches.lastIndex).first else from)..at()
            }
            assertFalse("usage events are not asked for ever", asked)
            return stretches
        }
        var id = 20
        val opens = { opened(id++, "com.android.phone") }
        val phone = listOf("com.android.phone")
        val both = listOf(notes, social)
        assertEquals("for a second more at most", listOf(1_500L..2_000L), covered(split, opens) { phone })
        val below = arrayOf(openWindow(19, screen, layer = 1), openWindow(2, top, focused = true), openWindow(1, bottom))
        assertEquals("listed, but not in front yet", listOf(1_500L..2_000L), covered(split, { opened(19, "com.android.phone") }, below) { phone })
        assertEquals("a ring", listOf(1_300L..2_000L), covered(split, enforcer::callStarts) { phone })
        assertEquals("it never came", listOf(500L..2_000L), covered(split, opens) { both })
        assertEquals("without usage access", listOf(500L..2_000L), covered(split, opens) { emptyList() })
        assertEquals("closed again", listOf(700L..2_000L), covered(split, opens) { at -> if (at < 600) phone else both })
        assertEquals("usage events are late", listOf(500L..700L, 1_500L..2_000L),
            covered(split, opens) { at -> if (at < 600) both else phone })
        assertEquals("it was beside the blocked app before", listOf(500L..2_000L), covered(besidePhone, opens) { phone + social })
        assertEquals(0, homes())
    }

    @Test @Config(sdk = [33, 34]) fun `a phone app that tells us once it is listed costs no more looks`() {
        opened(1, social)
        opened(2, notes)
        val split = arrayOf(openWindow(2, top, focused = true), openWindow(1, bottom))
        for ((starts, wait) in listOf({ opened(20, "com.android.phone") } to 500L, enforcer::callStarts to 300L)) {
            look(*split)
            ShadowSystemClock.advanceBy(Duration.ofSeconds(20))
            val before = requireNotNull(look(*split)).nextLook
            starts()
            val away = requireNotNull(look(*split))
            assertEquals(wait, away.nextLook)
            assertFalse(away.askUsage)
            ShadowSystemClock.advanceBy(Duration.ofMillis(wait))
            val back = requireNotNull(look(*split))
            assertEquals(listOf(bottom), covers().map { it.bounds() })
            assertFalse(back.askUsage)
            assertEquals(before, back.nextLook)
        }
    }

    /**
     * As on Android 10. An app that starts reports the picture Android shows first, which is never listed. Its own
     * window follows, and is listed without a size before it has one. The blocked half grows meanwhile.
     */
    @Test fun `the cover is back as soon as the list has the phone app beside the blocked one`() {
        opened(1, social)
        opened(5, home)
        val strip = Rect(0, 0, 400, 100)
        val homeScreen = openWindow(5, Rect(0, 100, 400, 800))
        fun divider(y: Int) = openWindow(6, Rect(0, y - 15, 400, y + 15), AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER)
        fun pass(ms: Long) = ShadowSystemClock.advanceBy(Duration.ofMillis(ms))
        fun phoneOpens(vararg known: AccessibilityWindowInfo): View {
            look(*known)
            assertEquals(1, covers().size)
            // Android 13 holds the event back until the window is listed.
            val picture = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
            opened(if (picture) 68 else 69, "com.android.phone")
            assertTrue("at once, without a look", views().isEmpty())
            look(*known)
            val prepared = waiting().single()
            assertEquals("no screen reader hears of it", 0, announce(prepared))
            main.idleFor(Duration.ofMillis(160))
            look(openWindow(69, Rect(0, 405, 800, 405), focused = true), *known)
            if (picture) opened(69, "com.android.phone")
            look(openWindow(69, Rect(0, 405, 800, 405), focused = true), *known)
            assertTrue("it may yet fill the screen", covers().isEmpty())
            main.idleFor(Duration.ofMillis(160))
            return prepared
        }
        val prepared = phoneOpens(homeScreen, openWindow(1, strip), divider(115)) as ViewGroup
        assertEquals(strip, prepared.bounds())
        look(openWindow(69, bottom, focused = true), openWindow(1, top), divider(400))
        assertSame("a new window takes longer than showing one", prepared, covers().single { it.bounds().top == 0 })
        assertEquals(Rect(0, 0, 400, 385), prepared.bounds())
        assertTrue(waiting().isEmpty())
        main.idleFor(Duration.ofMillis(250))
        assertEquals("the phone app is still opening, and the words would hold it up", 0, prepared.childCount)
        main.idleFor(Duration.ofMillis(50))
        assertEquals(1, prepared.childCount)
        assertEquals(1, announce(prepared))

        enforcer.clear()
        pass(10_000)
        phoneOpens(homeScreen, openWindow(1, strip), divider(115))
        look(openWindow(69, screen, focused = true), homeScreen, openWindow(1, strip), divider(115))
        assertTrue("a call gets the whole screen", views().isEmpty())

        enforcer.clear()
        pass(10_000)
        opened(7, "com.android.phone")
        val split = arrayOf(openWindow(7, bottom, focused = true), openWindow(1, top))
        look(*split)
        pass(10_000)
        opened(70, "com.android.incallui")
        look(*split)
        assertTrue("the phone app was there before, and its call screen has yet to come", covers().isEmpty())
        main.idleFor(Duration.ofMillis(160))
        assertEquals("there is room for words, but nobody would see them", 0, (waiting().single() as ViewGroup).childCount)
        opened(8, notes)
        look(openWindow(8, bottom, focused = true), openWindow(1, top))
        assertTrue("another app in between is not the call", covers().isEmpty())
        enforcer.callStarts()
        look(openWindow(70, screen, focused = true), *split)
        assertTrue(views().isEmpty())
        assertEquals(0, homes())
    }

    @Test @Config(sdk = [26]) fun `on Android 8 0 no window of ours is above the phone app`() {
        opened(1, social)
        opened(5, home)
        look(openWindow(5, bottom, focused = true), openWindow(1, top))
        assertEquals(1, covers().size)
        opened(70, "com.android.phone")
        look(openWindow(5, bottom, focused = true), openWindow(1, top))
        assertTrue("touches on the keypad would count as obscured", views().isEmpty())
        look(openWindow(70, bottom, focused = true), openWindow(1, top))
        assertEquals(1, covers().size)
    }

    @Test fun `a phone app that opens beside the blocked one just after our HOME gets no fading cover`() {
        opened(1, social)
        opened(5, home)
        assertTrue(quiet(openWindow(1, screen)).sentHome)
        assertNotEquals(0, covers().single().animations())
        opened(70, "com.android.phone")
        look(openWindow(5, bottom, focused = true), openWindow(1, top))
        main.idleFor(Duration.ofMillis(200))
        val prepared = waiting().single()
        look(openWindow(70, bottom, focused = true), openWindow(1, top))
        assertSame(prepared, covers().single())
        assertEquals(0, prepared.animations())
        main.idleFor(Duration.ofMillis(300))
        assertTrue(prepared.panels().isNotEmpty())
        assertEquals(1, homes())
    }

    @Test fun `a call that opens right after another window of the phone app gets the whole screen`() {
        opened(1, social)
        opened(5, home)
        look(openWindow(5, bottom, focused = true), openWindow(1, top))
        assertEquals(1, covers().size)
        opened(70, "com.android.phone")
        look(openWindow(5, bottom, focused = true), openWindow(1, top))
        val prepared = waiting().single()
        ShadowSystemClock.advanceBy(Duration.ofMillis(100))
        opened(71, "com.android.phone")
        assertSame("nothing was in sight", prepared, waiting().single())
        ShadowSystemClock.advanceBy(Duration.ofMillis(100))
        look(openWindow(70, bottom, focused = true), openWindow(1, top))
        assertTrue("the call may fill the screen, and the list be behind", covers().isEmpty())
        look(openWindow(71, screen, focused = true), openWindow(1, top))
        assertTrue(views().isEmpty())
        assertEquals(0, homes())

        enforcer.clear()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(10))
        look(openWindow(80, bottom, focused = true), openWindow(1, top))
        opened(81, "com.android.phone")
        opened(80, "com.android.phone")
        look(openWindow(80, bottom, focused = true), openWindow(1, top))
        assertTrue("it was there before the call, and says only now whose it is", covers().isEmpty())
        look(openWindow(82, bottom, focused = true), openWindow(1, top))
        opened(82, "com.android.phone")
        look(openWindow(82, bottom, focused = true), openWindow(1, top))
        assertEquals("Android 13 has told us which window will be listed",
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) 1 else 0, covers().size)
    }

    /** As on Android 14, where the list can be 450 ms behind. */
    @Test fun `opening dialogs in the phone app does not show the blocked app beside it`() {
        opened(1, social)
        opened(2, "com.android.phone")
        val popup = Rect(50, 100, 350, 300)
        val split = arrayOf(openWindow(2, top, focused = true), openWindow(1, bottom))
        look(*split)
        var open = 0
        var longest = 0
        var stretch = 0
        for (time in 0 until 60_000 step 50) {
            val shownFor = time % 700
            val dialog = 100 + time / 700
            if (shownFor == 0) opened(dialog, "com.android.phone")
            if (shownFor < 450) look(*split)
            else look(openWindow(dialog, popup, focused = true), openWindow(2, top), openWindow(1, bottom))
            stretch = if (covers().isEmpty()) stretch + 50 else 0
            if (stretch > 0) open += 50
            longest = maxOf(longest, stretch)
            ShadowSystemClock.advanceBy(Duration.ofMillis(50))
        }
        assertTrue("open for $open ms of 60 s", open <= 3_000)
        assertTrue("at most $longest ms at a time", longest <= 500)
    }

    @Test fun `a call made right after a dialog in the phone app still gets the whole screen`() {
        val audio = app.getSystemService(AudioManager::class.java)
        opened(1, social)
        opened(2, "com.android.phone")
        val popup = Rect(50, 100, 350, 300)
        val split = arrayOf(openWindow(2, top, focused = true), openWindow(1, bottom))
        val callScreen = openWindow(50, screen, focused = true)
        fun dialogThenDial() {
            enforcer.clear()
            audio.mode = AudioManager.MODE_NORMAL
            look(*split)
            opened(3, "com.android.phone")
            look(openWindow(3, popup, focused = true), *split)
            ShadowSystemClock.advanceBy(Duration.ofSeconds(3))
            look(*split)
            assertEquals(listOf(bottom), covers().map { it.bounds() })
        }
        dialogThenDial()
        opened(50, "com.android.incallui")
        assertEquals("until Android says there is a call", listOf(bottom), covers().map { it.bounds() })
        audio.mode = AudioManager.MODE_IN_CALL
        enforcer.callStarts()
        assertTrue(covers().isEmpty())
        look(*split)
        assertTrue(covers().isEmpty())
        look(callScreen)
        assertTrue(covers().isEmpty())

        // Android 8 to 11 never says so.
        dialogThenDial()
        opened(51, "com.android.incallui")
        look(openWindow(51, screen, focused = true))
        assertTrue(covers().isEmpty())

        dialogThenDial()
        audio.mode = AudioManager.MODE_IN_CALL
        opened(52, "com.android.incallui")
        assertTrue("during a call every window of it counts", covers().isEmpty())

        // Android reports the call first and lists its window 450 ms after it has opened.
        dialogThenDial()
        opened(53, "com.android.incallui")
        ShadowSystemClock.advanceBy(Duration.ofMillis(100))
        enforcer.callStarts()
        ShadowSystemClock.advanceBy(Duration.ofMillis(350))
        look(*split)
        assertTrue("its own window is known and has yet to come", covers().isEmpty())

        dialogThenDial()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(7))
        opened(54, "com.android.incallui")
        assertTrue("the last time was 10 seconds ago", covers().isEmpty())
        assertEquals(0, homes())
    }

    @Test fun `over the lock screen a listed app is covered and Home is left alone`() {
        opened(1, social)
        val look = requireNotNull(look(openWindow(1, screen), locked = true))
        assertEquals(listOf(social), look.blocked)
        assertEquals(1, covers().size)
        assertEquals(0, homes())
    }

    @Test fun `a gentle visit lifts the cover`() {
        opened(1, social)
        look(openWindow(1, screen))
        visiting = social
        assertTrue(requireNotNull(look(openWindow(1, screen))).blocked.isEmpty())
        assertTrue(covers().isEmpty())
    }

    @Test fun `losing the accessibility service takes the covers down`() {
        opened(1, social)
        look(openWindow(1, screen))
        val windows = Shadow.extract<ShadowWindowManagerImpl>(service.get().getSystemService(WindowManager::class.java))
        assertEquals(1, windows.views.size)
        service.get().onUnbind(null)
        assertTrue(windows.views.isEmpty())
        assertNull(ForegroundDetectorService.windows)
        assertEquals("the worker must look another way now", 2, checks)
    }

    @Test fun `a refused window is reported and tried again`() {
        var refuse = true
        val real = requireNotNull(app.getSystemService(WindowManager::class.java))
        val added = mutableListOf<View>()
        val windows = object : WindowManager by real {
            override fun addView(view: View, params: ViewGroup.LayoutParams) {
                if (refuse) throw WindowManager.BadTokenException()
                added += view
            }
            override fun removeViewImmediate(view: View) {
                added -= view
            }
        }
        val covers = BlockCovers(object : ContextWrapper(app) {
            override fun getSystemService(name: String): Any? =
                if (name == Context.WINDOW_SERVICE) windows else super.getSystemService(name)
        }) {}
        val cover = listOf(WindowPlan.Cover(1, social, 0, listOf(Box(0, 0, 400, 100))))
        covers.warmUp()
        assertFalse(covers.show(cover) { null })
        refuse = false
        assertTrue(covers.show(cover) { null })
        assertTrue(covers.show(cover) { null })
        assertEquals(1, added.size)
        covers.clear()
        assertTrue(added.isEmpty())
    }

    @Test fun `an allow list covers the chat head of an installed app`() {
        chosen = setOf(social)
        val head = Rect(320, 300, 400, 380)
        opened(1, notes)
        opened(2, social)
        val look = requireNotNull(look(
            openWindow(1, screen), openWindow(2, head, AccessibilityWindowInfo.TYPE_SYSTEM),
            rule = BlockDecider.Rule(BlockMode.ALLOW_SELECTED, setOf(notes))
        ))
        assertEquals(listOf(social), look.blocked)
        assertEquals(head, covers().single().bounds())
        assertEquals(0, homes())
    }

    // Names Android has not sent

    private fun rootOf(app: String) = AccessibilityNodeInfo.obtain().apply { packageName = app }

    /** Let the question reach the background thread and its answer come back. */
    private fun waitFor(what: String, done: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000
        while (!done()) {
            check(System.nanoTime() < deadline) { "Timed out waiting until $what" }
            main.idle()
            Thread.sleep(5)
        }
    }

    @Test @Config(sdk = [28]) fun `a window that never said whose it is gets asked, once, after a short wait`() {
        val window = openWindow(1, screen, root = rootOf(social))
        val first = requireNotNull(look(window))
        assertTrue(first.blocked.isEmpty() && first.applied)
        assertEquals(100L, first.nextLook)
        assertEquals(0, homes())
        ShadowSystemClock.advanceBy(Duration.ofMillis(100))
        look(window)
        val before = checks
        waitFor("the name is known") { checks > before }
        assertEquals(listOf(social), requireNotNull(look(window)).blocked)
        assertEquals(1, covers().size)
    }

    /** Look whenever the enforcer asks for it, like the monitor. Returns how often that was. */
    private fun watch(window: AccessibilityWindowInfo, duration: Long, until: () -> Boolean = { false }): Int {
        var looks = 0
        var inFront: List<String>? = null
        val end = SystemClock.elapsedRealtime() + duration
        while (true) {
            val asked = checks
            val seen = requireNotNull(look(window, inFront = inFront))
            inFront = listOf(social).takeIf { seen.askUsage }
            val next = SystemClock.elapsedRealtime() + seen.nextLook
            looks++
            // An answer comes from a background thread, so give it real time but no time on the clock.
            repeat(20) { main.idle(); Thread.sleep(1) }
            if (until()) break
            if (checks > asked) continue
            if (next > end) break
            ShadowSystemClock.advanceBy(Duration.ofMillis(next - SystemClock.elapsedRealtime()))
        }
        return looks
    }

    @Test @Config(sdk = [28]) fun `a window with no answer yet is asked again within the time an app may stay open`() {
        val window = openWindow(1, screen)
        val opened = SystemClock.elapsedRealtime()
        fun open() = SystemClock.elapsedRealtime() - opened
        watch(window, 10_000) {
            if (open() >= 200) shadowOf(window).setRoot(rootOf(social))
            covers().isNotEmpty()
        }
        assertEquals(1, covers().size)
        assertTrue("open for ${open()} ms", open() <= 450)
    }

    @Test @Config(sdk = [28]) fun `a window that never answers is soon asked only as often as the safety check`() {
        val window = openWindow(1, screen)
        watch(window, 2_000)
        val looks = watch(window, 60_000)
        assertTrue("$looks looks in a minute", looks <= 13)
        shadowOf(window).setRoot(rootOf(social))
        watch(window, 7_000) { homes() > 0 }
        assertEquals(1, homes())
    }

    @Test @Config(sdk = [28]) fun `a nameless window does not hold up the others`() {
        opened(2, social)
        val look = requireNotNull(look(openWindow(1, top), openWindow(2, bottom)))
        assertEquals(listOf(social), look.blocked)
        assertEquals(bottom, covers().single().bounds())
        assertEquals("who it is decides whether to go Home", 0, homes())
    }

    /** After a restart of the phone or of our process nobody has told us whose window it is. */
    @Test @Config(sdk = [28]) fun `a floating window that was open before we connected gets asked for its name`() {
        fun full(id: Int, owner: String?) = openWindow(id, screen, AccessibilityWindowInfo.TYPE_SYSTEM, focused = true,
            root = owner?.let(::rootOf))
        val overlay = full(92, "example.overlay")
        assertEquals(100L, requireNotNull(look(overlay)).nextLook)
        assertEquals(1, watch(overlay, 0))
        var asked = false
        watch(overlay, 1_000) { requireNotNull(look(overlay)).askUsage.also { asked = it } }
        assertTrue(asked)
        assertTrue(requireNotNull(look(overlay, inFront = listOf(social))).sentHome)

        val shade = full(95, "com.android.systemui")
        watch(shade, 1_000)
        val before = checks
        watch(shade, 20_000)
        assertEquals("its name is known now", before, checks)
        assertFalse(requireNotNull(look(shade)).askUsage)

        val silent = full(96, null)
        watch(silent, 2_000)
        val looks = watch(silent, 60_000)
        assertTrue("$looks looks in a minute", looks <= 13)
        assertFalse(requireNotNull(look(silent, inFront = listOf(social))).sentHome)
    }

    /** Robolectric knows only the question for a window's content that the app asks up to Android 12. */
    @Implements(AccessibilityWindowInfo::class)
    class AnsweringWindows : ShadowAccessibilityWindowInfo() {
        @Implementation(minSdk = Build.VERSION_CODES.TIRAMISU)
        fun getRoot(prefetchingStrategy: Int): AccessibilityNodeInfo? = getRoot()
    }

    /** With gestures instead of buttons nothing is listed in the strip below it, so it does not fill the screen. */
    @Test @Config(sdk = [26, 28, 34], shadows = [AnsweringWindows::class])
    fun `below a large window from before we connected a blocked app goes Home too`() {
        startOver(next = {})
        val overlay = openWindow(93, allButAStrip, AccessibilityWindowInfo.TYPE_SYSTEM, focused = true,
            root = rootOf("example.overlay"))
        watch(overlay, 2_000) { homes() > 0 }
        assertEquals(1, homes())
    }

    @Test @Config(sdk = [26, 28, 34], shadows = [AnsweringWindows::class])
    fun `a large window from before we connected does not hide an app that is listed below it`() {
        opened(1, social)
        opened(3, notes)
        val overlay = openWindow(93, allButAStrip, AccessibilityWindowInfo.TYPE_SYSTEM, root = rootOf("example.overlay"))
        val before = checks
        look(overlay, openWindow(3, screen, focused = true))
        ShadowSystemClock.advanceBy(Duration.ofMillis(100))
        look(overlay, openWindow(3, screen, focused = true))
        waitFor("the name is known") { checks > before }
        assertTrue(requireNotNull(look(overlay, openWindow(1, screen, focused = true))).sentHome)
    }

    @Test @Config(sdk = [26, 28, 34], shadows = [AnsweringWindows::class])
    fun `a large window on the lock screen is not asked for its name`() {
        val overlay = openWindow(93, allButAStrip, AccessibilityWindowInfo.TYPE_SYSTEM, root = rootOf("example.overlay"))
        repeat(5) {
            look(overlay, locked = true)
            repeat(20) { main.idle(); Thread.sleep(1) }
            ShadowSystemClock.advanceBy(Duration.ofMillis(200))
        }
        assertEquals(0, checks)
    }

    /** Music from before the blocked app has to stay known as such, or HOME would close it. */
    @Test @Config(sdk = [26, 28, 34]) fun `a large window that never says whose it is does not turn music into the blocked app's sound`() {
        opened(1, social)
        opened(3, notes)
        val silent = openWindow(96, allButAStrip, AccessibilityWindowInfo.TYPE_SYSTEM)
        look(silent, openWindow(3, screen, focused = true))
        ShadowSystemClock.advanceBy(Duration.ofMillis(2_000))
        playing(2)
        ShadowSystemClock.advanceBy(Duration.ofMillis(2_000))
        look(silent, openWindow(3, screen, focused = true))
        assertFalse(quiet(silent, openWindow(1, screen, focused = true)).sentHome)
        assertEquals(0, homes())
    }

    /** Reading anything from a window makes older Android versions send every change in it from then on. */
    @Test @Config(sdk = [28]) fun `a system window that hides nothing is never asked for its name`() {
        val bar = openWindow(90, statusBar, AccessibilityWindowInfo.TYPE_SYSTEM, root = rootOf("com.android.systemui"))
        val prompt = openWindow(91, dialog, AccessibilityWindowInfo.TYPE_SYSTEM, focused = true, root = rootOf("android"))
        repeat(10) {
            look(bar, prompt)
            repeat(20) { main.idle(); Thread.sleep(1) }
            ShadowSystemClock.advanceBy(Duration.ofMillis(200))
        }
        assertEquals(0, checks)
    }

    /** What Android 9 and 10 do: the list has a pop-up too far up and left, by the size of its shadow. */
    private fun shadowed(id: Int, real: Rect, pip: Boolean = false) = openWindow(
        id, Rect(real).apply { offset(-20, -20) }, pip = pip, root = rootOf(social).apply { setBoundsInScreen(real) })

    @Test @Config(sdk = [28, 29]) fun `a pop-up is covered where it is and not where Android lists it`() {
        opened(1, notes)
        opened(2, social)
        val below = openWindow(1, screen, focused = true)
        val real = Rect(50, 100, 350, 500)
        val before = checks
        look(below, shadowed(2, real))
        waitFor("its place is known") { checks > before }
        look(below, shadowed(2, real))
        assertEquals(real, covers().single().bounds())

        real.offset(30, 60)
        look(below, shadowed(2, real))
        assertEquals("the shadow keeps its size", real, covers().single().bounds())

        // Some makers show the app scaled down. It knows only its place at full size.
        opened(4, social)
        val scaled = Rect(50, 100, 200, 300)
        fun scaled() = openWindow(4, scaled, root = rootOf(social).apply { setBoundsInScreen(Rect(90, 120, 390, 520)) })
        look(below, scaled())
        repeat(20) { main.idle(); Thread.sleep(1) }
        look(below, scaled())
        assertEquals(scaled, covers().single().bounds())
        assertEquals(0, homes())
    }

    /** Anything else has no shadow, or Android allows for it. Reading a window costs battery. */
    @Test @Config(sdk = [26, 28, 29, 33]) fun `only a pop-up on Android 9 and 10 is asked for its place`() {
        opened(1, notes)
        opened(2, social)
        val small = Rect(200, 500, 380, 600)
        val windows = listOf(
            arrayOf(openWindow(1, top, focused = true), shadowed(2, bottom)),
            arrayOf(openWindow(1, screen, focused = true), shadowed(2, small, pip = true)),
            arrayOf(openWindow(1, screen, focused = true), shadowed(2, small)).takeIf { Build.VERSION.SDK_INT !in 28..29 },
            arrayOf(shadowed(2, screen))
        )
        val before = checks
        for (shown in windows.filterNotNull()) {
            look(*shown)
            repeat(20) { main.idle(); Thread.sleep(1) }
            look(*shown)
            val listed = Rect().also { bounds -> shown.last().getBoundsInScreen(bounds) }
            assertEquals(if (shown.size == 1) screen else listed, covers().single().bounds())
            enforcer.clear()
        }
        assertEquals(before, checks)
    }

    // Picture-in-picture

    @Test @Config(sdk = [28]) fun `a blocked picture-in-picture window is covered, closed and asked again if it stays`() {
        opened(1, notes)
        opened(2, social)
        val node = rootOf(social)
        fun closed() = shadowOf(node).performedActions.count { it == AccessibilityNodeInfo.ACTION_DISMISS }
        val small = Rect(200, 600, 380, 700)
        fun lookAgain() = requireNotNull(look(openWindow(1, screen), openWindow(2, small, pip = true, root = node)))
        assertEquals(1_000L, lookAgain().nextLook)
        assertEquals(small, covers().single().bounds())
        waitFor("it is closed") { closed() == 1 }
        lookAgain()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        lookAgain()
        waitFor("it is closed again") { closed() == 2 }
        assertEquals(0, homes())
        look(openWindow(1, screen))
        assertTrue(covers().isEmpty())
    }

    /** Android clears a picture-in-picture window's size and mode first, and then takes it away. */
    @Test fun `a closing picture-in-picture window listed at full size never covers what is in use`() {
        opened(1, home)
        opened(2, notes)
        opened(3, social)
        val small = Rect(200, 600, 380, 700)
        look(openWindow(1, screen, focused = true), openWindow(3, small, pip = true, root = rootOf(social)))
        assertEquals(small, covers().single().bounds())

        val closing = openWindow(3, screen)
        repeat(3) {
            ShadowSystemClock.advanceBy(Duration.ofMillis(100))
            look(openWindow(1, screen, focused = true), closing)
            assertEquals("the picture still fades out here", small, covers().single().bounds())
        }
        look(openWindow(2, screen), closing)
        assertEquals("nothing has the focus while an app opens", small, covers().single().bounds())
        repeat(20) {
            ShadowSystemClock.advanceBy(Duration.ofMillis(100))
            val look = requireNotNull(look(openWindow(2, screen, focused = true), closing))
            if (it >= 3) assertTrue("round $it", covers().isEmpty() && look.blocked.isEmpty() && look.otherApp)
            assertTrue(covers().none { cover -> cover.bounds() == screen })
        }
        assertEquals("Home would throw the person out of the allowed app", 0, homes())

        // Expanded instead of closed: now it is in front.
        playing(2)
        look(openWindow(2, screen), openWindow(3, screen, focused = true))
        assertEquals(screen, covers().single().bounds())
        assertTrue(quiet(openWindow(2, screen), openWindow(3, screen, focused = true)).sentHome)
    }

    @Test fun `an app that opens slowly stays covered until it has the focus`() {
        opened(1, home)
        opened(3, social)
        look(openWindow(1, screen, focused = true), openWindow(3, screen))
        ShadowSystemClock.advanceBy(Duration.ofMillis(100))
        repeat(20) {
            look(openWindow(1, screen), openWindow(3, screen))
            assertEquals("round $it", screen, covers().single().bounds())
            ShadowSystemClock.advanceBy(Duration.ofMillis(100))
        }
        look(openWindow(3, screen, focused = true))
        assertEquals(screen, covers().single().bounds())
        assertTrue(quiet(openWindow(3, screen, focused = true)).sentHome)
    }

    /** Counting it would take the "App blocked" card off the home screen and keep a visit going. */
    @Test fun `a window that is only still listed is not an app in use`() {
        opened(1, home)
        opened(3, social)
        val windows = arrayOf(openWindow(1, screen, focused = true), openWindow(3, screen))
        look(*windows)
        assertEquals(setOf(home, social), inView)
        ShadowSystemClock.advanceBy(Duration.ofMillis(500))
        assertFalse(requireNotNull(look(*windows)).otherApp)
        assertEquals(setOf(home), inView)
    }

    @Test fun `picture-in-picture only ever gets the lock`() {
        opened(3, social)
        // The window is already in that mode before it starts to shrink.
        look(openWindow(3, screen, pip = true, root = rootOf(social)))
        val cover = covers().single()
        main.idleFor(Duration.ofSeconds(1))
        assertTrue(cover.panels().isEmpty())
        val drawn = Bitmap.createBitmap(400, 800, Bitmap.Config.ARGB_8888)
        cover.draw(Canvas(drawn))
        assertNotEquals("the lock", drawn.getPixel(5, 5), drawn.getPixel(200, 400))
    }

    /** An app that turns into picture-in-picture when it is sent Home, as Android 17 lists it. */
    @Test fun `an app that shrinks into picture-in-picture after Home gives the home screen back`() {
        opened(1, home)
        opened(3, social)
        val launcher = openWindow(1, screen, focused = true)
        fun later(window: AccessibilityWindowInfo): List<Rect> {
            ShadowSystemClock.advanceBy(Duration.ofMillis(100))
            look(launcher, window)
            return covers().map { it.bounds() }
        }
        quiet(openWindow(3, screen, focused = true))
        assertEquals(listOf(screen), later(openWindow(3, screen)))
        repeat(5) { later(openWindow(3, screen)) }
        assertEquals("the home screen is in use", emptyList<Rect>(), later(openWindow(3, screen)))

        for (size in listOf(Rect(40, 100, 390, 760), Rect(120, 400, 385, 740))) {
            assertEquals("shrinking", listOf(size), later(openWindow(3, size)))
        }
        val small = Rect(200, 600, 380, 700)
        assertEquals(listOf(small), later(openWindow(3, small, pip = true, root = rootOf(social))))
        assertEquals("the person is already Home", 1, homes())
    }

    @Test fun `once another app has the focus the full cover goes, even if the blocked window stays listed`() {
        opened(1, home)
        opened(2, notes)
        opened(3, social)
        val stale = openWindow(3, screen)
        quiet(openWindow(3, screen, focused = true))
        assertEquals(1, homes())
        ShadowSystemClock.advanceBy(Duration.ofMillis(200))
        assertEquals(500L, requireNotNull(look(openWindow(1, screen, focused = true), stale)).nextLook)
        assertEquals("it is still closing", screen, covers().single().bounds())
        ShadowSystemClock.advanceBy(Duration.ofMillis(400))
        look(openWindow(2, screen, focused = true), stale)
        assertEquals("Home has done its work", 1, homes())
        ShadowSystemClock.advanceBy(Duration.ofMillis(100))
        repeat(10) {
            val look = requireNotNull(look(openWindow(2, screen, focused = true), stale))
            assertTrue(covers().isEmpty() && look.blocked.isEmpty() && look.otherApp)
            ShadowSystemClock.advanceBy(Duration.ofMillis(500))
        }
        assertEquals(1, homes())
        playing(2)
        look(openWindow(2, screen), openWindow(3, screen, focused = true))
        assertEquals(screen, covers().single().bounds())
        assertTrue(quiet(openWindow(2, screen), openWindow(3, screen, focused = true)).sentHome)
    }
}
