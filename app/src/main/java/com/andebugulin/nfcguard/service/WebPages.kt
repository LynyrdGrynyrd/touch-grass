package com.andebugulin.nfcguard.service

import android.content.Context
import android.os.SystemClock
import android.view.accessibility.AccessibilityWindowInfo
import androidx.annotation.MainThread
import com.andebugulin.nfcguard.AddressStrip
import com.andebugulin.nfcguard.BlockDecider
import com.andebugulin.nfcguard.BlockMode
import com.andebugulin.nfcguard.BlockedSite
import com.andebugulin.nfcguard.ScreenWindow
import com.andebugulin.nfcguard.SiteRules
import com.andebugulin.nfcguard.data.InstalledApps
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Finds the websites of blocked apps, in browsers and in web apps installed on the Home screen.
 *
 * It reads an address only while a browser is in view and the rule could block a site. It keeps the
 * last one of each window in memory and drops it with the window.
 */
@MainThread
internal class WebPages(
    private val context: Context,
    private val scope: CoroutineScope,
    private val requestCheck: () -> Unit,
    /** Whether to report every change inside windows, so that a new address is noticed. */
    private val watchContent: (Boolean) -> Unit,
    /** Calls into the browser, so it never runs on the main thread. */
    private val readAddress: (AccessibilityWindowInfo, browser: String) -> AddressBar.Reading?,
    private val afterReading: () -> Unit
) {
    private class Page(val browser: String, var window: AccessibilityWindowInfo) {
        var host: String? = null
        var bar = AddressStrip(0, 0, 0, 0)
        var stale = false
        var reading = false
        var readAt = -READ_GAP_MS
    }

    private val pages = HashMap<Int, Page>()
    private var watching = false

    private class Opened(val webApp: String, val at: Long)
    private var lastWebApp: Opened? = null

    /**
     * Whose window this is. A web app shows its splash screen itself, then its page in a browser
     * window without an address bar. That window belongs to the web app that has just opened.
     *
     * @param known the owner found earlier. A page stays with its web app when it comes back later.
     */
    fun ownerOf(app: String, activity: String?, known: String?): String {
        if (known != null && known != app && AddressBar.webApkHost(context, known) != null) return known
        val now = SystemClock.elapsedRealtime()
        if (AddressBar.webApkHost(context, app) != null) lastWebApp = Opened(app, now)
        if (activity != WEB_APP_ACTIVITY) return app
        return lastWebApp?.takeIf { now - it.at < WEB_APP_START_MS }?.webApp ?: app
    }

    /** The blocked app a web app stands for, or [owner] itself. An allow list names web apps like any other app. */
    fun appBehind(owner: String, rule: BlockDecider.Rule, exempt: Set<String>): String {
        if (rule.blockMode == BlockMode.ALLOW_SELECTED) return owner
        return AddressBar.webApkHost(context, owner)?.let { blockedApp(it, rule, exempt) } ?: owner
    }

    /** Browser windows showing a blocked site, by window ID. Answers from memory and asks for a fresh reading. */
    fun blocked(
        listed: List<AccessibilityWindowInfo>, windows: List<ScreenWindow>, rule: BlockDecider.Rule, exempt: Set<String>
    ): Map<Int, BlockedSite> {
        val inView = HashSet<Int>()
        if (rule.blockMode == BlockMode.ALLOW_SELECTED || rule.apps.any(SiteRules::hasSite)) {
            for ((window, info) in windows.zip(listed)) {
                val app = window.app
                if (window.kind != ScreenWindow.Kind.APP || app == null || BlockDecider.blocks(rule, app, exempt) ||
                    !AddressBar.isBrowser(context, app)) continue
                inView += window.id
                pages.getOrPut(window.id) { Page(app, info) }.window = info
            }
        }
        pages.keys.retainAll(inView)
        watch(pages.isNotEmpty())
        for ((id, page) in pages) read(id, page)
        return buildMap {
            for ((id, page) in pages) {
                val host = page.host ?: continue
                blockedApp(host, rule, exempt)?.let { put(id, BlockedSite(it, host, page.bar,
                    newTabIn = page.browser.takeIf { browser -> AddressBar.opensNewTab(context, browser) })) }
            }
        }
    }

    fun contentChanged(window: Int) {
        pages[window]?.let { read(window, it) }
    }

    fun clear() {
        pages.clear()
        watch(false)
    }

    private fun watch(watch: Boolean) {
        if (watching == watch) return
        watching = watch
        watchContent(watch)
    }

    private fun blockedApp(host: String, rule: BlockDecider.Rule, exempt: Set<String>): String? =
        SiteRules.blockedAppFor(host, rule.blockMode,
            isBlocked = { BlockDecider.blocks(rule, it, exempt) },
            isInstalled = { InstalledApps.isInstalled(context, it) })

    /** A busy page reports many changes. Read at most once per [READ_GAP_MS], and once more after the last. */
    private fun read(id: Int, page: Page) {
        page.stale = true
        if (page.reading) return
        page.reading = true
        scope.launch {
            while (page.stale && pages[id] === page) {
                delay(page.readAt + READ_GAP_MS - SystemClock.elapsedRealtime())
                page.stale = false
                page.readAt = SystemClock.elapsedRealtime()
                val window = page.window
                val reading = withContext(Dispatchers.IO) { readAddress(window, page.browser) }
                afterReading()
                // Without an address on the screen, or while one is typed, the page is still the last one.
                if (reading == null) continue
                val host = if (reading.editing) page.host else reading.host
                if (host == page.host && reading.bar == page.bar) continue
                page.host = host
                page.bar = reading.bar
                if (pages[id] === page) requestCheck()
            }
            page.reading = false
        }
    }

    private companion object {
        const val READ_GAP_MS = 200L
        /** Chrome and browsers built from it open installed web apps in this activity. */
        const val WEB_APP_ACTIVITY = "org.chromium.chrome.browser.webapps.SameTaskWebApkActivity"
        /** From the splash screen to the page, when the browser has to start first. */
        const val WEB_APP_START_MS = 10_000L
    }
}
