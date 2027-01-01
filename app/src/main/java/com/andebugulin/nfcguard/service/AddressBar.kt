package com.andebugulin.nfcguard.service

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.net.toUri
import com.andebugulin.nfcguard.AddressStrip
import com.andebugulin.nfcguard.SiteRules
import java.util.concurrent.ConcurrentHashMap

/**
 * Reads which site a browser shows from its address bar, and checks which of the browser's own screens is showing:
 * its start page, its tab overview or its video player. It reads no text there, and nothing else in the window.
 *
 * Every lookup goes through `findAccessibilityNodeInfosByViewId`, which matches the browser's own
 * Android views on screen. Page content has no view ids there, so it is never read and cannot
 * imitate the bar.
 */
object AddressBar {

    /**
     * [host] is null when the browser shows no site: a new tab, search words, its start page, its tab overview.
     * It is also null while [editing], when the page behind is still the previous site.
     * [bar] is the strip to keep usable, so the user can go somewhere else.
     */
    data class Reading(val host: String?, val bar: AddressStrip, val editing: Boolean)

    private data class Browser(
        val address: List<String>,
        /** The toolbar around the address, where its id is known. */
        val toolbar: String? = null,
        /** Shown instead of the address while typing, when it is a separate field. */
        val editor: String? = null,
        /** The start page or the tab overview, shown instead of a page and without an address we can find. */
        val noPage: String? = null,
        val composeToolbar: String? = null,
        /** Opens an empty tab. Null unless the browser's own source says that it does. */
        val newTab: (() -> Intent)? = null
    )

    /** Chrome, its Custom Tabs and browsers built from it. An unknown browser without these views reads as null. */
    private val CHROMIUM = Browser(listOf("url_bar"), toolbar = "toolbar", noPage = "hub_main_container")

    /** Focus and older Firefox use Android views. Newer Firefox draws its toolbar in Compose. */
    private val MOZILLA = Browser(
        listOf("mozac_browser_toolbar_url_view"),
        toolbar = "mozac_browser_toolbar_origin_view",
        editor = "mozac_browser_toolbar_edit_url_view",
        noPage = "homepageView",
        composeToolbar = "composable_toolbar"
    )

    private const val DUCKDUCKGO = "com.duckduckgo.mobile.android"
    private const val EMPTY_PAGE = "about:blank"

    // Samsung, Opera and Yandex publish no source. Their ids come from Bitwarden's
    // accessibility/util/BrowserUtil.kt, the others from each browser's own layouts.
    private val BROWSERS: Map<String, Browser> = buildMap {
        for (name in listOf(
            "com.android.chrome", "com.chrome.beta", "com.chrome.dev", "com.chrome.canary", "org.chromium.chrome",
            "com.brave.browser", "com.brave.browser_beta", "com.brave.browser_nightly"
        )) put(name, CHROMIUM.copy(
            // The one page of its own that it opens for other apps, and always in a new tab.
            newTab = { Intent(Intent.ACTION_VIEW, EMPTY_PAGE.toUri()).addCategory(Intent.CATEGORY_BROWSABLE) }
        ))
        for (name in listOf(
            "org.mozilla.firefox", "org.mozilla.firefox_beta", "org.mozilla.fenix", "org.mozilla.fennec_fdroid",
            "org.torproject.torbrowser", "org.ironfoxoss.ironfox", "io.github.forkmaintainers.iceraven"
        )) put(name, MOZILLA.copy(
            // It takes only web addresses as links, but any address as a search.
            newTab = { Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, EMPTY_PAGE) }
        ))
        for (name in listOf("org.mozilla.focus", "org.mozilla.focus.beta", "org.mozilla.focus.nightly", "org.mozilla.klar"))
            put(name, MOZILLA)
        for (name in listOf("com.sec.android.app.sbrowser", "com.sec.android.app.sbrowser.beta"))
            put(name, Browser(listOf("location_bar_edit_text")))
        for (name in listOf(
            "com.opera.browser", "com.opera.browser.beta", "com.opera.mini.native", "com.opera.mini.native.beta"
        )) put(name, Browser(listOf("url_field")))
        for (name in listOf("com.opera.gx", "com.opera.touch")) put(name, Browser(listOf("addressbarEdit")))
        put("com.yandex.browser", Browser(listOf("bro_omnibar_address_title_text", "bro_omnibox_collapsed_title")))
        put(DUCKDUCKGO, Browser(
            listOf("omnibarTextInput", "customTabDomain", "customTabDomainOnly"), toolbar = "toolbarContainer",
            newTab = { Intent("com.duckduckgo.mobile.android.NEW_SEARCH") }
        ))
    }

    // Compose test tags inside Firefox's toolbar view.
    private const val COMPOSE_ADDRESS = "ADDRESSBAR_URL_BOX"
    private const val COMPOSE_EDITOR = "ADDRESSBAR_SEARCH_BOX"

    /** DuckDuckGo plays YouTube videos in its own player, which shows this icon and no address. */
    private val DUCK_PLAYER_ICONS = listOf("duckPlayerIcon", "customTabDuckPlayerIcon")

    /**
     * Null when no address is on screen: the bar scrolled away, a video fills the screen, a web app
     * hides it, or the browser is unknown. The last reading of that window still holds then.
     */
    fun read(root: AccessibilityNodeInfo, browserPackage: String): Reading? {
        val browser = BROWSERS[browserPackage] ?: CHROMIUM
        fun find(id: String): AccessibilityNodeInfo? =
            root.findAccessibilityNodeInfosByViewId("$browserPackage:id/$id").firstOrNull()
        fun reading(strip: AccessibilityNodeInfo, host: String? = null, editing: Boolean = false): Reading {
            val window = root.bounds()
            val bounds = strip.bounds()
            return Reading(host, AddressStrip(bounds.top - window.top, bounds.bottom - window.top,
                window.width(), window.height()), editing)
        }

        browser.address.firstNotNullOfOrNull(::find)?.let { address ->
            val strip = browser.toolbar?.let(::find)?.takeIf { it.bounds().contains(address.bounds()) }
                ?: address
            if (address.isFocused && address.isEditable) return reading(strip, editing = true)
            if (browserPackage == DUCKDUCKGO && DUCK_PLAYER_ICONS.any { find(it) != null }) {
                return reading(strip, "youtube.com")
            }
            return reading(strip, address.text?.let(SiteRules::hostOf))
        }
        browser.editor?.let(::find)?.let { return reading(it, editing = true) }
        browser.composeToolbar?.let(::find)?.let { toolbar ->
            toolbar.descendant(COMPOSE_ADDRESS)?.let { address ->
                return reading(toolbar, address.contentDescription?.let(::describedHost))
            }
            if (toolbar.descendant(COMPOSE_EDITOR) != null) return reading(toolbar, editing = true)
        }
        // Last, because an address on screen is always the better answer.
        return browser.noPage?.let(::find)?.let { reading(it) }
    }

    /**
     * Firefox describes its Compose address as "title address. hint". A normal tab leaves the title
     * empty, so the text starts with a space, and can show search words as the address. A Custom Tab
     * puts the page's title, which may name another site, before the host.
     */
    private fun describedHost(description: CharSequence): String? {
        val words = description.trim().split(' ')
        val addresses = if (description.startsWith(' ')) words.take(1) else words.asReversed()
        return addresses.filter { it.endsWith('.') }.firstNotNullOfOrNull(SiteRules::hostOf)
    }

    private fun AccessibilityNodeInfo.descendant(testTag: String): AccessibilityNodeInfo? {
        for (index in 0 until childCount) {
            val child = getChild(index) ?: continue
            if (child.viewIdResourceName == testTag) return child
            child.descendant(testTag)?.let { return it }
        }
        return null
    }

    /** From Android 14 on in the window itself. Places on the screen shrink with a window that is still opening. */
    private fun AccessibilityNodeInfo.bounds() = Rect().also {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) getBoundsInWindow(it) else getBoundsInScreen(it)
    }

    private val browsers = ConcurrentHashMap<String, Boolean>()

    /** Whether the app opens any web address, not only links to its own site. */
    fun isBrowser(context: Context, packageName: String): Boolean = browsers.getOrPut(packageName) {
        // No host, so an app that lists its hosts does not match. AndroidX finds Custom Tabs
        // providers this way. MATCH_ALL because Android otherwise returns only the default browser.
        listOf("http://", "https://").all { address ->
            val intent = Intent(Intent.ACTION_VIEW, address.toUri())
                .addCategory(Intent.CATEGORY_BROWSABLE).setPackage(packageName)
            context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_ALL).isNotEmpty()
        }
    }

    /** What opens an empty tab in this browser, where the person can enter another address. */
    fun newTab(browser: String): Intent? = BROWSERS[browser]?.newTab?.invoke()?.setPackage(browser)

    private val opensNewTab = ConcurrentHashMap<String, Boolean>()

    /** Whether we know how, and this version of the browser takes it. */
    fun opensNewTab(context: Context, browser: String): Boolean = opensNewTab.getOrPut(browser) {
        newTab(browser)?.resolveActivity(context.packageManager) != null
    }

    private val webApkHosts = ConcurrentHashMap<String, String>()

    /**
     * The site of a web app Chrome installed on the Home screen as its own package, or null.
     * After its splash screen the page runs in a window of the browser, without an address bar.
     */
    fun webApkHost(context: Context, packageName: String): String? {
        if (!packageName.startsWith("org.chromium.webapk.")) return null
        return webApkHosts.getOrPut(packageName) {
            val metaData = try {
                context.packageManager.getApplicationInfo(packageName, PackageManager.GET_META_DATA).metaData
            } catch (_: PackageManager.NameNotFoundException) {
                null
            }
            metaData?.getString("org.chromium.webapk.shell_apk.startUrl")?.let(SiteRules::hostOf).orEmpty()
        }.ifEmpty { null }
    }
}
