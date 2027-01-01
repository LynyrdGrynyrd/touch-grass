package com.andebugulin.nfcguard.service

import android.app.Application
import android.app.SearchManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ApplicationProvider
import com.andebugulin.nfcguard.AddressStrip
import com.andebugulin.nfcguard.testing.installApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Trees copy the view ids and texts of each browser's toolbar. Whether a shipped browser still uses
 * them needs a phone.
 */
@RunWith(RobolectricTestRunner::class)
class AddressBarTest {

    /**
     * Android looks up view ids among the views on screen. [virtual] nodes (web pages, Compose) are
     * not views, so only walking to them finds them. [reads] records every node whose text was read.
     */
    private class Node(
        id: String? = null,
        text: String? = null,
        description: String? = null,
        val virtual: Boolean = false,
        val shown: Boolean = true,
        focused: Boolean = false,
        editable: Boolean = false,
        bounds: Rect = Rect(100, 60, 900, 160),
        inWindow: Rect = bounds,
        val children: List<Node> = emptyList()
    ) : AccessibilityNodeInfo() {
        var read = false

        init {
            viewIdResourceName = id
            this.text = text
            contentDescription = description
            isFocused = focused
            isEditable = editable
            setBoundsInScreen(bounds)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) setBoundsInWindow(inWindow)
        }

        override fun getText(): CharSequence? = super.getText().also { read = true }
        override fun getContentDescription(): CharSequence? = super.getContentDescription().also { read = true }
        override fun getChildCount() = children.size
        override fun getChild(index: Int) = children[index]
        override fun findAccessibilityNodeInfosByViewId(viewId: String): List<AccessibilityNodeInfo> =
            if (!shown || virtual) emptyList()
            else listOf(this).filter { it.viewIdResourceName == viewId } +
                children.flatMap { it.findAccessibilityNodeInfosByViewId(viewId) }

        fun all(): List<Node> = listOf(this) + children.flatMap { it.all() }
    }

    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val screen = Rect(0, 0, 1080, 2400)
    private val toolbar = Rect(0, 50, 1080, 200)
    private val strip = AddressStrip(50, 200, 1080, 2400)

    private fun window(vararg children: Node) = Node(bounds = screen, children = children.toList())

    /** A page that imitates every address bar and the browser's own screens, and names another site. */
    private fun page() = Node(virtual = true, bounds = screen, text = "reddit.com", children = listOf(
        "com.android.chrome:id/url_bar", "com.android.chrome:id/hub_main_container",
        "org.mozilla.firefox:id/composable_toolbar", "org.mozilla.firefox:id/homepageView", "ADDRESSBAR_URL_BOX"
    ).map { Node(it, "reddit.com", " reddit.com. Search", virtual = true) })

    private fun chrome(address: Node?, name: String = "com.android.chrome", vararg others: Node) = window(
        page(), Node("$name:id/toolbar", bounds = toolbar, children = listOfNotNull(address)), *others
    )

    private fun chromeBar(text: String?, name: String = "com.android.chrome", focused: Boolean = false) =
        Node("$name:id/url_bar", text, focused = focused, editable = true)

    // ─── reading the site ─────────────────────────────────────────────────

    @Test fun `reads the site and the toolbar strip in Chrome`() {
        assertEquals(
            AddressBar.Reading("instagram.com", strip, editing = false),
            AddressBar.read(chrome(chromeBar("instagram.com/reels")), "com.android.chrome")
        )
    }

    @Test fun `reads any browser built from Chromium without listing it`() {
        for (name in listOf("com.chrome.beta", "com.microsoft.emmx", "com.brave.browser", "com.vivaldi.browser", "org.example.fork")) {
            assertEquals(name, "instagram.com", AddressBar.read(chrome(chromeBar("instagram.com", name), name), name)?.host)
        }
    }

    @Test fun `reads a Chrome Custom Tab, whose address is not editable`() {
        val address = Node("com.android.chrome:id/url_bar", "www.instagram.com. Dangerous")
        assertEquals("instagram.com", AddressBar.read(chrome(address), "com.android.chrome")?.host)
    }

    @Test fun `reads browsers with their own view ids`() {
        for ((name, id) in listOf(
            "com.sec.android.app.sbrowser" to "location_bar_edit_text",
            "com.opera.browser" to "url_field",
            "com.opera.mini.native" to "url_field",
            "com.opera.gx" to "addressbarEdit",
            "com.yandex.browser" to "bro_omnibar_address_title_text",
            "com.duckduckgo.mobile.android" to "omnibarTextInput",
            "com.duckduckgo.mobile.android" to "customTabDomain",
            "org.mozilla.focus" to "mozac_browser_toolbar_url_view",
            "org.mozilla.firefox" to "mozac_browser_toolbar_url_view"
        )) {
            val reading = AddressBar.read(window(page(), Node("$name:id/$id", "https://m.instagram.com/")), name)
            // Without a known toolbar, the row of the address stays usable across the window.
            assertEquals(name, AddressBar.Reading("m.instagram.com", AddressStrip(60, 160, 1080, 2400), false), reading)
        }
    }

    @Test fun `a strip that does not hold the address is not used`() {
        val name = "com.android.chrome"
        val other = Node("$name:id/toolbar", bounds = Rect(0, 0, 1080, 40))
        val reading = AddressBar.read(window(other, chromeBar("instagram.com")), name)
        assertEquals(AddressStrip(60, 160, 1080, 2400), reading?.bar)
    }

    @Test fun `keeps the strip inside a split screen window`() {
        val name = "com.android.chrome"
        val root = Node(bounds = Rect(0, 1200, 1080, 2400), inWindow = Rect(0, 0, 1080, 1200), children = listOf(
            Node("$name:id/url_bar", "x.com", bounds = Rect(100, 1210, 900, 1300), inWindow = Rect(100, 10, 900, 100))))
        assertEquals(AddressStrip(10, 100, 1080, 1200), AddressBar.read(root, name)?.bar)
    }

    private fun growing() = Node(bounds = Rect(108, 240, 972, 2160), inWindow = screen, children = listOf(
        Node("com.android.chrome:id/toolbar", bounds = Rect(108, 280, 972, 400), inWindow = toolbar, children = listOf(
            Node("com.android.chrome:id/url_bar", "x.com", bounds = Rect(188, 288, 828, 368), inWindow = Rect(100, 60, 900, 160))))))

    @Test fun `a window that is still growing already tells where its bar will be`() {
        assertEquals(strip, AddressBar.read(growing(), "com.android.chrome")?.bar)
    }

    @Config(sdk = [33]) @Test fun `Android 13 tells the bar and its window at the same size`() {
        assertEquals(AddressStrip(40, 160, 864, 1920), AddressBar.read(growing(), "com.android.chrome")?.bar)
    }

    @Test fun `a bar at the bottom and one that is half gone are where they are`() {
        val name = "com.android.chrome"
        fun bar(bounds: Rect) = AddressBar.read(window(Node("$name:id/toolbar", bounds = bounds, children = listOf(
            Node("$name:id/url_bar", "x.com", bounds = bounds)))), name)?.bar
        assertEquals(AddressStrip(2200, 2350, 1080, 2400), bar(Rect(0, 2200, 1080, 2350)))
        assertEquals(AddressStrip(0, 60, 1080, 2400), bar(Rect(0, 0, 1080, 60)))
    }

    @Test fun `search words and an empty tab show no site`() {
        for (text in listOf("instagram login", "Search or type URL", "", null)) {
            val reading = AddressBar.read(chrome(chromeBar(text)), "com.android.chrome")
            assertEquals("<$text>", AddressBar.Reading(null, strip, false), reading)
        }
    }

    @Test fun `typing an address is not a visit`() {
        assertEquals(
            AddressBar.Reading(null, strip, editing = true),
            AddressBar.read(chrome(chromeBar("instagram.com", focused = true)), "com.android.chrome")
        )
        val firefox = window(page(), Node("org.mozilla.firefox:id/mozac_browser_toolbar_edit_url_view", "instagram.com"))
        assertTrue(AddressBar.read(firefox, "org.mozilla.firefox")!!.editing)
    }

    @Test fun `the Chrome tab switcher shows no site`() {
        val name = "com.android.chrome"
        val hidden = Node("$name:id/url_bar", "instagram.com", shown = false)
        val switcher = Node("$name:id/hub_main_container", bounds = screen)
        assertEquals(AddressBar.Reading(null, AddressStrip(0, 2400, 1080, 2400), false), AddressBar.read(chrome(hidden, name, switcher), name))
    }

    @Test fun `an address off screen reads as nothing at all`() {
        val hidden = Node("com.android.chrome:id/url_bar", "instagram.com", shown = false)
        assertNull(AddressBar.read(chrome(hidden), "com.android.chrome"))
        assertNull(AddressBar.read(window(page()), "com.example.unknown"))
    }

    @Test fun `DuckDuckGo's video player counts as YouTube`() {
        val name = "com.duckduckgo.mobile.android"
        val root = window(Node("$name:id/omnibarTextInput", "Duck Player"), Node("$name:id/duckPlayerIcon"))
        assertEquals("youtube.com", AddressBar.read(root, name)?.host)
        val search = window(Node("$name:id/omnibarTextInput", "Duck Player"), Node("$name:id/duckPlayerIcon", shown = false))
        assertNull(AddressBar.read(search, name)?.host)
    }

    // ─── a new tab from outside ───────────────────────────────────────────

    /** Whether a shipped browser still takes these needs a phone too. */
    @Test fun `a new tab is offered only where the browser is known to open one and takes it`() {
        fun offered(name: String, vararg schemes: String, action: String? = null): Intent? {
            installApp(name, "http", "https", *schemes)
            if (action != null) shadowOf(app.packageManager).addIntentFilterForActivity(ComponentName(name, "$name.Main"),
                IntentFilter(action).apply { addCategory(Intent.CATEGORY_DEFAULT) })
            return AddressBar.newTab(name).takeIf { AddressBar.opensNewTab(app, name) }
        }
        for (name in listOf("com.android.chrome", "com.brave.browser")) {
            val intent = requireNotNull(offered(name, "about"))
            assertEquals(listOf(Intent.ACTION_VIEW, "about:blank", name), listOf(intent.action, intent.dataString, intent.`package`))
        }
        assertNull("this one has dropped it", offered("com.chrome.beta"))
        val firefox = requireNotNull(offered("org.mozilla.firefox", action = Intent.ACTION_WEB_SEARCH))
        assertEquals("about:blank", firefox.getStringExtra(SearchManager.QUERY))
        assertEquals("org.mozilla.firefox", firefox.`package`)
        val duckDuckGo = "com.duckduckgo.mobile.android"
        assertEquals(duckDuckGo, offered(duckDuckGo, action = "$duckDuckGo.NEW_SEARCH")?.`package`)
        // That one takes an address does not tell that it opens it in a new tab.
        for (name in listOf("com.sec.android.app.sbrowser", "com.opera.browser", "com.opera.gx", "com.yandex.browser",
            "com.microsoft.emmx", "org.example.fork")) assertNull(name, offered(name, "about"))
        for (name in listOf("org.mozilla.focus", "org.mozilla.klar"))
            assertNull(name, offered(name, "about", action = Intent.ACTION_WEB_SEARCH))
    }

    // ─── Firefox's Compose toolbar ────────────────────────────────────────

    private fun firefox(tag: String, description: String?, text: String? = null) = window(page(), Node(
        "org.mozilla.firefox:id/composable_toolbar", bounds = toolbar, children = listOf(Node(children = listOf(
            Node("ADDRESSBAR_TABS_COUNTER", virtual = true),
            Node(virtual = true, children = listOf(Node(tag, text, description, virtual = true)))
        )))
    ))

    private fun firefoxHost(description: String) =
        AddressBar.read(firefox("ADDRESSBAR_URL_BOX", description), "org.mozilla.firefox")!!.host

    @Test fun `reads Firefox's Compose toolbar`() {
        assertEquals(
            AddressBar.Reading("instagram.com", strip, false),
            AddressBar.read(firefox("ADDRESSBAR_URL_BOX", " instagram.com/reels. Search or enter address"), "org.mozilla.firefox")
        )
        assertEquals("instagram.com", firefoxHost(" www.instagram.com. 検索語句または URL を入力"))
    }

    @Test fun `search words in Firefox are not a site`() {
        assertNull(firefoxHost(" instagram.com login. Search or enter address"))
        assertNull(firefoxHost(" delete instagram.com. Search or enter address"))
        assertNull(firefoxHost("Search or enter address"))
    }

    @Test fun `a page title in a Firefox Custom Tab cannot stand in for its host`() {
        assertEquals("example.com", firefoxHost("Why I left instagram.com. A story example.com. Search or enter address"))
        assertEquals("instagram.com", firefoxHost("Instagram instagram.com. Search or enter address"))
    }

    /** Otherwise its cover would stay after Back from a blocked site. The toolbar there is no view, so its id finds nothing. */
    @Test fun `Firefox's start page ends the last site, and only that page does`() {
        val name = "org.mozilla.firefox"
        val start = Node("$name:id/homepageView", bounds = screen, children = listOf(Node("$name:id/composable_toolbar", virtual = true,
            children = listOf(Node("ADDRESSBAR_URL_BOX", description = "Search or enter address", virtual = true)))))
        val (page, bar) = firefox("ADDRESSBAR_URL_BOX", " instagram.com. Search or enter address").children
        assertEquals("instagram.com", AddressBar.read(window(page, bar), name)?.host)
        assertNull("its bar has scrolled away", AddressBar.read(window(page), name))
        assertEquals(AddressBar.Reading(null, AddressStrip(0, 2400, 1080, 2400), false), AddressBar.read(window(start), name))
        assertEquals("a page that comes up over it", "instagram.com", AddressBar.read(window(start, page, bar), name)?.host)
    }

    @Test fun `typing in Firefox's Compose toolbar is not a visit`() {
        assertEquals(
            AddressBar.Reading(null, strip, editing = true),
            AddressBar.read(firefox("ADDRESSBAR_SEARCH_BOX", null, "instagram.com"), "org.mozilla.firefox")
        )
    }

    @Test fun `Firefox's short bar over the keyboard keeps the last reading`() {
        // It names only the registrable domain, which would turn music.youtube.com into youtube.com.
        val short = firefox("MINIMAL_ADDRESS_BAR", "Entering text in youtube.com. Double tap to stop")
        assertNull(AddressBar.read(short, "org.mozilla.firefox"))
    }

    // ─── privacy ──────────────────────────────────────────────────────────

    /** View ids of the nodes whose text was read. */
    private fun readFrom(root: Node, browser: String): List<String?> {
        AddressBar.read(root, browser)
        return root.all().filter { it.read }.map { it.viewIdResourceName }
    }

    @Test fun `reads no text outside the address`() {
        val chrome = "com.android.chrome"
        assertEquals(listOf("$chrome:id/url_bar"), readFrom(window(chromeBar("instagram.com"),
            Node("$chrome:id/title", "Private"), Node(virtual = true, text = "Private")), chrome))
        assertEquals(emptyList<String>(), readFrom(chrome(chromeBar("my private search", focused = true)), chrome))
        assertEquals(listOf("ADDRESSBAR_URL_BOX"),
            readFrom(firefox("ADDRESSBAR_URL_BOX", " instagram.com. Search or enter address"), "org.mozilla.firefox"))
        assertEquals(emptyList<String>(),
            readFrom(firefox("ADDRESSBAR_SEARCH_BOX", null, "my private search"), "org.mozilla.firefox"))
    }

    // ─── which apps are browsers ──────────────────────────────────────────

    @Test fun `a browser opens any web address`() {
        installApp("com.example.browser", "http", "https")
        installApp("com.example.site", "http", "https", host = "example.com")
        installApp("com.example.plain")
        assertTrue(AddressBar.isBrowser(app, "com.example.browser"))
        assertFalse(AddressBar.isBrowser(app, "com.example.site"))
        assertFalse(AddressBar.isBrowser(app, "com.example.plain"))
        assertFalse(AddressBar.isBrowser(app, "com.example.missing"))
    }

    // ─── installed web apps ───────────────────────────────────────────────

    @Test fun `an installed web app names its site`() {
        val start = Bundle().apply { putString("org.chromium.webapk.shell_apk.startUrl", "https://www.instagram.com/?pwa=1") }
        installApp("org.chromium.webapk.a1", metaData = start)
        installApp("org.chromium.webapk.a2")
        installApp("com.example.copy", metaData = start)
        assertEquals("instagram.com", AddressBar.webApkHost(app, "org.chromium.webapk.a1"))
        assertNull(AddressBar.webApkHost(app, "org.chromium.webapk.a2"))
        assertNull(AddressBar.webApkHost(app, "org.chromium.webapk.missing"))
        assertNull(AddressBar.webApkHost(app, "com.example.copy"))
    }
}
