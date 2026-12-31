package com.andebugulin.nfcguard.service

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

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

    private fun window(vararg children: Node) = Node(bounds = screen, children = children.toList())

    /** A page that imitates every address bar and names another site. */
    private fun page() = Node(virtual = true, bounds = screen, text = "reddit.com", children = listOf(
        "com.android.chrome:id/url_bar", "org.mozilla.firefox:id/composable_toolbar", "ADDRESSBAR_URL_BOX"
    ).map { Node(it, "reddit.com", " reddit.com. Search", virtual = true) })

    private fun chrome(address: Node?, name: String = "com.android.chrome", vararg others: Node) = window(
        page(), Node("$name:id/toolbar", bounds = toolbar, children = listOfNotNull(address)), *others
    )

    private fun chromeBar(text: String?, name: String = "com.android.chrome", focused: Boolean = false) =
        Node("$name:id/url_bar", text, focused = focused, editable = true)

    // ─── reading the site ─────────────────────────────────────────────────

    @Test fun `reads the site and the toolbar strip in Chrome`() {
        assertEquals(
            AddressBar.Reading("instagram.com", toolbar, editing = false),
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
            assertEquals(name, AddressBar.Reading("m.instagram.com", Rect(0, 60, 1080, 160), false), reading)
        }
    }

    @Test fun `a strip that does not hold the address is not used`() {
        val name = "com.android.chrome"
        val other = Node("$name:id/toolbar", bounds = Rect(0, 0, 1080, 40))
        val reading = AddressBar.read(window(other, chromeBar("instagram.com")), name)
        assertEquals(Rect(0, 60, 1080, 160), reading?.bar)
    }

    @Test fun `keeps the strip inside a split screen window`() {
        val name = "com.android.chrome"
        val root = Node(bounds = Rect(0, 1200, 1080, 2400),
            children = listOf(Node("$name:id/url_bar", "x.com", bounds = Rect(100, 1210, 900, 1300))))
        assertEquals(Rect(0, 1210, 1080, 1300), AddressBar.read(root, name)?.bar)
    }

    @Test fun `search words and an empty tab show no site`() {
        for (text in listOf("instagram login", "Search or type URL", "", null)) {
            val reading = AddressBar.read(chrome(chromeBar(text)), "com.android.chrome")
            assertEquals("<$text>", AddressBar.Reading(null, toolbar, false), reading)
        }
    }

    @Test fun `typing an address is not a visit`() {
        assertEquals(
            AddressBar.Reading(null, toolbar, editing = true),
            AddressBar.read(chrome(chromeBar("instagram.com", focused = true)), "com.android.chrome")
        )
        val firefox = window(page(), Node("org.mozilla.firefox:id/mozac_browser_toolbar_edit_url_view", "instagram.com"))
        assertTrue(AddressBar.read(firefox, "org.mozilla.firefox")!!.editing)
    }

    @Test fun `the Chrome tab switcher shows no site`() {
        val name = "com.android.chrome"
        val hidden = Node("$name:id/url_bar", "instagram.com", shown = false)
        val switcher = Node("$name:id/hub_main_container", bounds = screen)
        assertEquals(AddressBar.Reading(null, screen, false), AddressBar.read(chrome(hidden, name, switcher), name))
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
            AddressBar.Reading("instagram.com", toolbar, false),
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

    @Test fun `typing in Firefox's Compose toolbar is not a visit`() {
        assertEquals(
            AddressBar.Reading(null, toolbar, editing = true),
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

    private fun install(name: String, vararg schemes: String, host: String? = null, metaData: Bundle? = null) {
        val packages = shadowOf(app.packageManager)
        packages.installPackage(PackageInfo().apply {
            packageName = name
            applicationInfo = ApplicationInfo().apply { packageName = name; this.metaData = metaData }
        })
        val activity = ComponentName(name, "$name.Main")
        packages.addActivityIfNotPresent(activity)
        if (schemes.isNotEmpty()) packages.addIntentFilterForActivity(activity, IntentFilter(Intent.ACTION_VIEW).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            addCategory(Intent.CATEGORY_BROWSABLE)
            schemes.forEach(::addDataScheme)
            if (host != null) addDataAuthority(host, null)
        })
    }

    @Test fun `a browser opens any web address`() {
        install("com.example.browser", "http", "https")
        install("com.example.site", "http", "https", host = "example.com")
        install("com.example.plain")
        assertTrue(AddressBar.isBrowser(app, "com.example.browser"))
        assertFalse(AddressBar.isBrowser(app, "com.example.site"))
        assertFalse(AddressBar.isBrowser(app, "com.example.plain"))
        assertFalse(AddressBar.isBrowser(app, "com.example.missing"))
    }

    // ─── installed web apps ───────────────────────────────────────────────

    @Test fun `an installed web app names its site`() {
        val start = Bundle().apply { putString("org.chromium.webapk.shell_apk.startUrl", "https://www.instagram.com/?pwa=1") }
        install("org.chromium.webapk.a1", metaData = start)
        install("org.chromium.webapk.a2")
        install("com.example.copy", metaData = start)
        assertEquals("instagram.com", AddressBar.webApkHost(app, "org.chromium.webapk.a1"))
        assertNull(AddressBar.webApkHost(app, "org.chromium.webapk.a2"))
        assertNull(AddressBar.webApkHost(app, "org.chromium.webapk.missing"))
        assertNull(AddressBar.webApkHost(app, "com.example.copy"))
    }
}
