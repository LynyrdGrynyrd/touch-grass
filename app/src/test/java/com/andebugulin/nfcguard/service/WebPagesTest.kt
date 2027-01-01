package com.andebugulin.nfcguard.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Application
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Button
import android.widget.TextView
import androidx.core.view.descendants
import androidx.core.view.isVisible
import androidx.test.core.app.ApplicationProvider
import com.andebugulin.nfcguard.AddressStrip
import com.andebugulin.nfcguard.BlockDecider
import com.andebugulin.nfcguard.BlockMode
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.service.AddressBar.Reading
import com.andebugulin.nfcguard.testing.connectAccessibilityService
import com.andebugulin.nfcguard.testing.grantOverlayPermission
import com.andebugulin.nfcguard.testing.installApp
import com.andebugulin.nfcguard.testing.openWindow
import com.andebugulin.nfcguard.testing.resetAppStateRepository
import com.andebugulin.nfcguard.testing.windowEvent
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.shadows.ShadowWindowManagerImpl
import org.robolectric.util.ReflectionHelpers

/** Websites of blocked apps, from a made-up address bar to the cover. Reading a real bar is `AddressBarTest`'s. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w400dp-h800dp-mdpi", sdk = [28, 34])
class WebPagesTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val main = shadowOf(Looper.getMainLooper())
    private val service = connectAccessibilityService()

    private val browser = "com.example.browser"
    private val instagram = "com.instagram.android"
    private val webApp = "org.chromium.webapk.test1"
    private val webAppActivity = "org.chromium.chrome.browser.webapps.SameTaskWebApkActivity"
    private val screen = Rect(0, 0, 400, 800)
    private val bar = AddressStrip(24, 80, 400, 800)
    private val belowBar = listOf(Rect(0, 80, 400, 800), Rect(0, 0, 400, 24))

    /** What the browser shows, by window. */
    private val shown = mutableMapOf<Int, Reading?>()
    private val reads = AtomicInteger()
    private var stuck: CountDownLatch? = null
    private val readThreads = mutableSetOf<Thread>()

    private var checks = 0
    private var watchingContent = false
    private lateinit var enforcer: WindowEnforcer
    private var rule = BlockDecider.Rule(BlockMode.BLOCK_SELECTED, setOf(instagram))
    private var visiting: (Set<String>?) -> String? = { null }
    private var reason: BlockReason? = BlockReason(instagram, false, listOf(BlockReason.Cause("Deep Work")))

    @Before fun setUp() {
        resetAppStateRepository()
        grantOverlayPermission()
        shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        installApp(browser, "http", "https")
        installApp(webApp, metaData = Bundle().apply {
            putString("org.chromium.webapk.shell_apk.startUrl", "https://www.instagram.com/")
        })
        enforcer = WindowEnforcer(service.get(), { checks++ }, { watchingContent = it }) { window, _ ->
            reads.incrementAndGet()
            synchronized(readThreads) { readThreads += Thread.currentThread() }
            shown[window.id].also { stuck?.await(2, TimeUnit.SECONDS) }
        }
        enforcer.observed(1, browser, null)
    }

    @After fun tearDown() {
        stuck?.countDown()
        enforcer.close()
        ForegroundDetectorService.watchWindows(false)
        service.destroy()
    }

    private fun look(
        vararg windows: AccessibilityWindowInfo = arrayOf(openWindow(1, screen)), inFront: List<String>? = null
    ): WindowEnforcer.Look {
        shadowOf(service.get()).setWindows(windows.toList())
        return requireNotNull(enforcer.enforce(
            rule, PhonePackages.Found(setOf("example.home"), setOf(app.packageName)), false, inFront, visiting) { reason })
    }

    private fun shows(host: String?, editing: Boolean = false, window: Int = 1, bar: AddressStrip = this.bar) {
        shown[window] = Reading(host, bar, editing)
    }

    private fun waitUntil(what: String, done: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000
        while (!done()) {
            check(System.nanoTime() < deadline) { "Timed out waiting until $what" }
            main.idle()
            Thread.sleep(2)
        }
    }

    /** Let the reading that is due finish, as the service would before it looks again. */
    private fun settle() {
        main.idleFor(Duration.ofMillis(200))
        val before = reads.get()
        enforcer.contentChanged(1)
        waitUntil("the address is read") {
            main.idleFor(Duration.ofMillis(200))
            reads.get() > before
        }
        repeat(20) { main.idle(); Thread.sleep(1) }
    }

    private fun covers(): List<View> = Shadow.extract<ShadowWindowManagerImpl>(
        service.get().getSystemService(WindowManager::class.java)).views.toList()
    private fun View.bounds() = (layoutParams as WindowManager.LayoutParams).let { Rect(it.x, it.y, it.x + it.width, it.y + it.height) }
    private fun covered() = covers().map { it.bounds() }.toSet()
    private fun homes() = shadowOf(service.get()).globalActionsPerformed.count { it == AccessibilityService.GLOBAL_ACTION_HOME }
    private fun words() = covers().flatMap { (it as CoverView).descendants.filterIsInstance<TextView>() }
        .map { it.text.toString() }

    @Test fun `a blocked site is covered up to the address bar and never sent Home`() {
        shows("instagram.com")
        assertTrue("nothing is known yet", look().blocked.isEmpty())
        waitUntil("the address is read") { checks > 0 }
        val look = look()
        assertEquals(listOf(instagram), look.blocked)
        assertTrue(look.applied && look.otherApp)
        assertEquals(belowBar.toSet(), covered())
        repeat(20) {
            ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
            look(inFront = listOf(browser))
        }
        assertEquals(0, homes())
        assertFalse("reading calls into the browser", Looper.getMainLooper().thread in readThreads)
    }

    @Test fun `the cover names the app, or the site when the app is not installed`() {
        shows("m.instagram.com")
        val page = openWindow(1, screen, focused = true)
        look(page)
        settle()
        look(page)
        settle()
        assertTrue(words().toString(), "m.instagram.com is blocked" in words())

        installApp(instagram)
        shadowOf(app.packageManager).getInternalMutablePackageInfo(instagram).applicationInfo!!.nonLocalizedLabel = "Instagram"
        look(page)
        assertTrue(words().toString(), "Instagram is blocked" in words())
    }

    private fun newTab() = covers().flatMap { (it as CoverView).descendants.filterIsInstance<Button>() }
        .singleOrNull { it.isVisible && it.text == app.getString(R.string.block_new_tab) }

    /** An address that never loads used to uncover the old page for as long as the browser waited. */
    @Test fun `where a new tab can be opened the bar is covered too, until it names no blocked site`() {
        val chrome = "com.android.chrome"
        installApp(chrome, "http", "https", "about")
        enforcer.observed(1, chrome, null)
        val window = openWindow(1, screen, focused = true)
        fun seen(host: String?): Set<Rect> {
            shows(host)
            repeat(2) {
                look(window)
                settle()
            }
            look(window)
            return covered()
        }
        assertEquals(setOf(screen), seen("instagram.com"))
        shown[1] = null
        settle()
        look(window)
        assertEquals("the bar has scrolled away", setOf(screen), covered())

        requireNotNull(newTab()).performClick()
        val opened = shadowOf(app).nextStartedActivity
        assertEquals(listOf(Intent.ACTION_VIEW, "about:blank", chrome), listOf(opened.action, opened.dataString, opened.`package`))
        look(window)
        assertEquals("until the new tab is there", setOf(screen), covered())
        assertTrue("an empty tab", seen(null).isEmpty())

        assertEquals(setOf(screen), seen("m.instagram.com"))
        assertTrue("the page before", seen("example.com").isEmpty())
    }

    @Test fun `where no new tab can be opened the bar stays free and no button is offered`() {
        installApp(browser, "http", "https", "about")
        shows("instagram.com")
        val window = openWindow(1, screen, focused = true)
        repeat(3) {
            look(window)
            settle()
        }
        assertEquals(belowBar.toSet(), covered())
        assertTrue("instagram.com is blocked" in words())
        assertNull(newTab())
    }

    @Test fun `typing or a hidden bar keeps the decision and another site ends it`() {
        shows("instagram.com")
        look()
        settle()
        look()
        assertTrue(covered().isNotEmpty())

        shown[1] = null
        settle()
        look()
        assertEquals("scrolling the bar away must not uncover the page", belowBar.toSet(), covered())

        shows(null, editing = true)
        settle()
        look()
        assertEquals(belowBar.toSet(), covered())

        shows("example.com")
        settle()
        look()
        assertTrue(covered().isEmpty())

        shows("instagram.com")
        settle()
        look()
        assertTrue(covered().isNotEmpty())
        shows(null)
        settle()
        look()
        assertTrue("the tab switcher shows no site", covered().isEmpty())
    }

    @Test fun `a browser read while it opens needs no other reading once it is open`() {
        val growing = Rect(40, 80, 360, 720)
        shows("instagram.com")
        look(openWindow(1, growing, focused = true))
        settle()
        look(openWindow(1, growing, focused = true))
        assertEquals("covered where it will be", belowBar.toSet(), covered())

        shows("instagram.com", bar = AddressStrip(19, 64, 320, 640))
        settle()
        look(openWindow(1, growing, focused = true))
        assertEquals("Android 13 tells only its size now", setOf(Rect(40, 80, 360, 99), Rect(40, 144, 360, 720)), covered())
        val before = reads.get()
        look(openWindow(1, screen, focused = true))
        assertEquals(belowBar.toSet(), covered())
        assertEquals(before, reads.get())
    }

    /** While someone swipes back, Android makes the browser smaller and shows what is behind it. */
    @Config(sdk = [34])
    @Test fun `swiping back from a blocked site leaves nothing over what comes next`() {
        shows("instagram.com")
        val open = openWindow(1, screen, focused = true)
        val smaller = openWindow(1, Rect(40, 80, 360, 720), layer = 2, focused = true)
        enforcer.observed(2, "example.home", null)
        for (behind in listOf(listOf(), listOf(openWindow(2, screen, layer = 1)))) {
            look(open)
            settle()
            look(open)
            assertEquals(belowBar.toSet(), covered())
            val before = reads.get()

            look(smaller, *behind.toTypedArray())
            if (behind.isEmpty()) assertEquals("Android 16 and 17 do not list what is behind", belowBar.toSet(), covered())
            else assertEquals("Android 14 does", setOf(Rect(40, 80, 360, 99), Rect(40, 144, 360, 720)), covered())
            look(open)
            assertEquals("taken back", belowBar.toSet(), covered())
            assertEquals(before, reads.get())

            look(smaller, *behind.toTypedArray())
            look(openWindow(2, screen, focused = true))
            assertEquals("let go", emptySet<Rect>(), covered())
        }
        assertEquals(0, homes())
    }

    @Test fun `a bar that has scrolled away keeps its place when the phone is turned`() {
        shows("instagram.com")
        look()
        settle()
        shown[1] = null
        look(openWindow(1, Rect(0, 0, 800, 400)))
        assertEquals(setOf(Rect(0, 0, 800, 24), Rect(0, 80, 800, 400)), covered())
        settle()
        look(openWindow(1, Rect(0, 0, 800, 400)))
        assertEquals(setOf(Rect(0, 0, 800, 24), Rect(0, 80, 800, 400)), covered())
    }

    @Test fun `a new address is noticed from an event`() {
        shows("example.com")
        look()
        settle()
        shows("instagram.com")
        val before = checks
        enforcer.contentChanged(1)
        waitUntil("a check is asked for") {
            main.idleFor(Duration.ofMillis(200))
            checks > before
        }
        assertEquals(listOf(instagram), look().blocked)
    }

    @Test fun `a busy page is read five times a second at most`() {
        shows("example.com")
        look()
        settle()
        val before = reads.get()
        repeat(50) {
            enforcer.contentChanged(1)
            main.idleFor(Duration.ofMillis(20))
            Thread.sleep(2)
        }
        val read = reads.get() - before
        assertTrue("$read reads in a second", read in 1..6)
    }

    @Test fun `an address that changes during a reading is read once more`() {
        stuck = CountDownLatch(1)
        shows("example.com")
        look()
        waitUntil("the browser is asked") { reads.get() == 1 }
        shows("instagram.com")
        enforcer.contentChanged(1)
        stuck?.countDown()
        waitUntil("the address is read again") {
            main.idleFor(Duration.ofMillis(200))
            checks == 2
        }
        assertEquals(listOf(instagram), look().blocked)
    }

    @Test fun `the decision goes away with the window`() {
        shows("instagram.com")
        look()
        settle()
        look()
        assertTrue(covered().isNotEmpty())
        enforcer.observed(2, "example.notes", null)
        look(openWindow(2, screen))
        assertTrue(covered().isEmpty())
        shown[1] = null
        assertTrue("another window later must not inherit it", look().blocked.isEmpty())
    }

    /** Android lists no app below such a window. */
    @Test fun `a blocked site stays covered below a window that takes every touch`() {
        shows("instagram.com")
        look()
        settle()
        look()
        assertEquals(belowBar.toSet(), covered())
        val dialog = openWindow(91, Rect(50, 300, 350, 500), AccessibilityWindowInfo.TYPE_SYSTEM, focused = true)
        val around = setOf(Rect(0, 0, 400, 24), Rect(0, 80, 400, 300), Rect(0, 300, 50, 500),
            Rect(350, 300, 400, 500), Rect(0, 500, 400, 800))
        look(dialog)
        assertEquals(around, covered())
        settle()
        look(dialog, inFront = listOf(browser))
        assertEquals(around, covered())
        look()
        assertEquals("nothing has to be read again first", belowBar.toSet(), covered())
        look(openWindow(92, screen, AccessibilityWindowInfo.TYPE_SYSTEM, focused = true).also { enforcer.observed(92, "com.android.systemui", null) })
        assertEquals("behind the notification shade too", belowBar.toSet(), covered())
    }

    @Config(sdk = [34], shadows = [WindowEnforcerTest.WindowsWithCards::class, WindowEnforcerTest.Layer::class,
        WindowEnforcerTest.LayerChanges::class, WindowEnforcerTest.HardwareBitmap::class])
    @Test fun `only a web app gets a cover inside its window, a browser never does`() {
        val cards = Shadow.extract<WindowEnforcerTest.WindowsWithCards>(service.get())
        shows("instagram.com")
        look()
        settle()
        look()
        assertEquals(belowBar.toSet(), covered())
        assertTrue("another tab can be allowed", cards.attached.isEmpty())

        enforcer.observed(5, webApp, "$webApp.SplashActivity")
        look(openWindow(5, screen))
        enforcer.observed(6, browser, webAppActivity)
        look(openWindow(6, screen))
        assertEquals(setOf(5, 6), cards.inside())
        look(openWindow(1, screen))
        assertEquals(setOf(5, 6), cards.inside())
    }

    @Test fun `a web app that opens its page stays covered below a window that takes every touch`() {
        enforcer.observed(5, webApp, "$webApp.SplashActivity")
        look(openWindow(5, screen))
        val dialog = openWindow(91, Rect(50, 300, 350, 500), AccessibilityWindowInfo.TYPE_SYSTEM, focused = true)
        look(dialog)
        val around = covered()
        assertEquals(4, around.size)
        enforcer.observed(6, browser, webAppActivity)
        look(dialog)
        assertEquals(around, covered())
    }

    @Test fun `no other window is asked for the address of a browser that is not listed`() {
        val read = mutableSetOf<Int>()
        enforcer.close()
        enforcer = WindowEnforcer(service.get(), {}, {}) { window, _ -> null.also { synchronized(read) { read += window.id } } }
        enforcer.observed(91, "android", null)
        val dialog = openWindow(91, Rect(50, 300, 350, 500), AccessibilityWindowInfo.TYPE_SYSTEM, focused = true)
        look(dialog)
        main.idleFor(Duration.ofMillis(200))
        look(dialog, inFront = listOf(browser))
        repeat(20) { main.idleFor(Duration.ofMillis(200)); Thread.sleep(1) }
        assertEquals(emptySet<Int>(), synchronized(read) { read.toSet() })
    }

    @Test fun `content events are asked for only while a browser could show a blocked site`() {
        look()
        assertTrue(watchingContent)
        enforcer.observed(2, "example.notes", null)
        look(openWindow(2, screen))
        assertFalse(watchingContent)

        // No blocked app has a site, so there is no reason to read any address.
        rule = BlockDecider.Rule(BlockMode.BLOCK_SELECTED, setOf("example.social"))
        val before = reads.get()
        look()
        assertFalse(watchingContent)
        // The browser itself is blocked, whatever it shows.
        rule = BlockDecider.Rule(BlockMode.BLOCK_SELECTED, setOf(instagram, browser))
        look()
        assertFalse(watchingContent)
        settleNothing()
        assertEquals(before, reads.get())

        rule = BlockDecider.Rule(BlockMode.BLOCK_SELECTED, setOf(instagram))
        look()
        assertTrue(watchingContent)
        enforcer.clear()
        assertFalse(watchingContent)
    }

    private fun settleNothing() = repeat(20) {
        main.idleFor(Duration.ofMillis(50))
        Thread.sleep(1)
    }

    @Test fun `the service subscribes to content events and drops them again`() {
        ForegroundDetectorService.watchWindows(true)
        fun info(): AccessibilityServiceInfo = ReflectionHelpers.getField(service.get(), "mInfo")
        fun reportsContent() = info().eventTypes and AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED != 0
        fun lookFromService(id: Int, name: String) {
            service.get().onAccessibilityEvent(windowEvent(id, name))
            shadowOf(service.get()).setWindows(listOf(openWindow(id, screen)))
            requireNotNull(ForegroundDetectorService.windows).enforce(
                rule, PhonePackages.Found(emptySet(), emptySet()), false, null, { null }, { null })
        }
        assertFalse(reportsContent())
        lookFromService(1, browser)
        assertTrue(reportsContent())
        assertTrue(info().flags and AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS != 0)
        assertTrue("windows still count", info().eventTypes and AccessibilityEvent.TYPE_WINDOWS_CHANGED != 0)

        var looks = 0
        ForegroundDetectorService.onWindowsChanged = { looks++ }
        service.get().onAccessibilityEvent(AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED))
        ForegroundDetectorService.onWindowsChanged = null
        assertEquals("a change inside a window says nothing about the windows", 0, looks)

        lookFromService(2, "example.notes")
        assertFalse(reportsContent())
        assertEquals(0, info().flags and AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS)
    }

    @Test fun `a frozen browser does not hold up other windows`() {
        stuck = CountDownLatch(1)
        shows("instagram.com")
        look()
        waitUntil("the browser is asked") { reads.get() == 1 }
        enforcer.observed(2, instagram, null)
        val look = look(openWindow(1, Rect(0, 0, 400, 395)), openWindow(2, Rect(0, 405, 400, 800)))
        assertEquals(listOf(instagram), look.blocked)
        assertEquals(setOf(Rect(0, 405, 400, 800)), covered())
        repeat(20) { enforcer.contentChanged(1) }
        settleNothing()
        assertEquals("one question at a time", 1, reads.get())
    }

    @Test fun `an allow list blocks the sites of installed apps it leaves out`() {
        rule = BlockDecider.Rule(BlockMode.ALLOW_SELECTED, setOf(browser))
        shows("instagram.com")
        look()
        settle()
        assertTrue("this phone has no such app", look().blocked.isEmpty())
        installApp(instagram)
        assertEquals(listOf(instagram), look().blocked)
        assertEquals(0, homes())
    }

    @Test fun `a short visit to the app covers its site too`() {
        shows("instagram.com")
        look()
        settle()
        var inView: Set<String>? = null
        visiting = { inView = it; instagram }
        assertTrue(look().blocked.isEmpty())
        assertTrue(covered().isEmpty())
        assertEquals("the visit lasts while the site is in view", setOf(browser, instagram), inView)
    }

    // Web apps on the Home screen

    @Test fun `a web app is blocked at its splash screen and on its page`() {
        enforcer.observed(5, webApp, "$webApp.SplashActivity")
        assertEquals(listOf(instagram), look(openWindow(5, screen)).blocked)
        assertEquals(setOf(screen), covered())

        // The page is a browser window without an address bar.
        look(openWindow(1, screen))
        enforcer.observed(6, browser, webAppActivity)
        assertEquals(listOf(instagram), look(openWindow(5, screen), openWindow(6, screen)).blocked)
        assertEquals(setOf(screen), covered())

        // Much later, straight from Recents.
        look(openWindow(1, screen))
        ShadowSystemClock.advanceBy(Duration.ofMinutes(1))
        enforcer.observed(6, browser, webAppActivity)
        enforcer.observed(6, browser, "android.widget.FrameLayout")
        assertEquals(listOf(instagram), look(openWindow(6, screen)).blocked)
    }

    @Test fun `other web apps and ordinary browser windows stay open`() {
        val notes = "org.chromium.webapk.test2"
        installApp(notes, metaData = Bundle().apply {
            putString("org.chromium.webapk.shell_apk.startUrl", "https://notes.example/")
        })
        enforcer.observed(5, webApp, null)
        enforcer.observed(7, notes, null)
        enforcer.observed(8, browser, webAppActivity)
        assertTrue(look(openWindow(7, screen), openWindow(8, screen)).blocked.isEmpty())

        enforcer.observed(5, webApp, null)
        enforcer.observed(9, browser, "org.chromium.chrome.browser.ChromeTabbedActivity")
        assertTrue(look(openWindow(9, screen)).blocked.isEmpty())
        assertEquals(0, homes())
    }

    @Test fun `an allow list treats a web app like any app, page included`() {
        rule = BlockDecider.Rule(BlockMode.ALLOW_SELECTED, setOf(webApp))
        enforcer.observed(5, webApp, null)
        enforcer.observed(6, browser, webAppActivity)
        assertTrue(look(openWindow(5, screen), openWindow(6, screen)).blocked.isEmpty())

        rule = BlockDecider.Rule(BlockMode.ALLOW_SELECTED, setOf(browser))
        assertEquals(listOf(webApp), look(openWindow(6, screen)).blocked)
    }
}
