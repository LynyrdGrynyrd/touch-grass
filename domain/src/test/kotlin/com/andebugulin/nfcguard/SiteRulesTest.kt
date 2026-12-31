package com.andebugulin.nfcguard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class SiteRulesTest {

    private val instagram = "com.instagram.android"
    private val youtube = "com.google.android.youtube"
    private val youtubeMusic = "com.google.android.apps.youtube.music"
    private val tiktok = "com.zhiliaoapp.musically"
    private val tiktokAsia = "com.ss.android.ugc.trill"
    private val amazon = "com.amazon.mShop.android.shopping"

    /** As the service asks it: [apps] is the block list or the allow list. */
    private fun blockedApp(
        host: String, vararg apps: String, mode: BlockMode = BlockMode.BLOCK_SELECTED, installed: Set<String>? = null
    ) = SiteRules.blockedAppFor(host, mode,
        isBlocked = { BlockDecider.decide(it, false, setOf("m1"), apps.toSet(), mode) == BlockDecider.Decision.BLOCK },
        isInstalled = { installed == null || it in installed })

    private fun assertHost(expected: String?, vararg texts: String) =
        texts.forEach { assertEquals("address text <$it>", expected, SiteRules.hostOf(it)) }

    // ─── hostOf: addresses ──────────────────────────────────────────────────

    @Test fun hostOf_readsAnAddressWithOrWithoutItsParts() = assertHost(
        "instagram.com",
        "instagram.com",
        "www.instagram.com",
        "Instagram.COM",
        "  instagram.com  ",
        "https://instagram.com",
        "HTTP://www.instagram.com/",
        "https://www.instagram.com/reels/?hl=en#top",
        "instagram.com/reels/abc",
        "instagram.com?next=/a",
        "instagram.com#top",
        "instagram.com:443/reels",
        "https://instagram.com:8443",
        "instagram.com.",
        "instagram.com./reels",
        "view-source:https://www.instagram.com/"
    )

    @Test fun hostOf_keepsSubdomains() {
        assertHost("m.youtube.com", "m.youtube.com/watch?v=abc", "https://m.youtube.com")
        assertHost("old.reddit.com", "old.reddit.com/r/all")
    }

    @Test fun hostOf_ignoresTextABrowserAddsAfterTheAddress() = assertHost(
        "instagram.com",
        "instagram.com. Dangerous",
        "instagram.com. Search or enter address",
        "instagram.com\u00A0Instagram",
        "https://instagram.com/a Instagram"
    )

    @Test fun hostOf_ignoresDirectionMarksAndInvisibleCharacters() = assertHost(
        "instagram.com",
        "\u200Einstagram.com\u200E",
        "\u200F\u202Ahttps://www.instagram.com/\u202C",
        "\u2066instagram.com\u2069",
        "\uFEFFinsta\u200Bgram.com",
        "insta\u00ADgram.com"
    )

    @Test fun hostOf_turnsInternationalNamesIntoAscii() {
        assertHost("xn--bcher-kva.example", "bücher.example", "https://www.BÜCHER.example/a", "xn--bcher-kva.example")
        assertHost("instagram.com", "ｉｎｓｔａｇｒａｍ.com", "instagram。com")
        assertHost("xn--9dbne9b.xn--4dbrk0ce", "\u200Fשלום.ישראל")
    }

    @Test fun hostOf_doesNotTakeALookalikeForTheRealSite() {
        val host = SiteRules.hostOf("іnstagram.com")!! // Cyrillic і
        assertTrue(host, host.startsWith("xn--"))
        assertNull(blockedApp(host, instagram))
    }

    @Test fun hostOf_readsTheRealHostAfterCredentials() {
        assertHost("evil.example", "https://instagram.com@evil.example/", "https://instagram.com:pw@evil.example")
        assertHost("instagram.com", "https://user:pw@instagram.com/")
        assertHost("evil.example", "https://evil.example/@instagram.com", "https://evil.example\\@instagram.com")
    }

    @Test fun hostOf_onlyAcceptsElidedTextWhenTheSiteIsStillCertain() {
        assertHost("instagram.com", "\u2026.instagram.com/reels", "instagram.com/reels/ab\u2026", "instagram.com/\u2026")
        // Could be notinstagram.com, or instagram.com.evil.example.
        assertHost(null, "\u2026instagram.com", "instagram.com\u2026", "insta\u2026ram.com")
    }

    // ─── hostOf: not addresses ──────────────────────────────────────────────

    @Test fun hostOf_isNullForSearchWords() = assertHost(
        null,
        "", " ", "instagram", "instagram login", "instagram.com login", "is instagram.com down",
        "how to delete instagram.com", "what is x.com?", "3.14", "10.0", "vs. instagram", "a..b", ".com", "com.",
        "me@instagram.com", "Search or type URL", "\u0628\u062D\u062B instagram.com"
    )

    @Test fun hostOf_isNullForInternalPagesAndOtherSchemes() = assertHost(
        null,
        "about:blank", "about:home", "chrome://settings", "chrome-native://newtab", "edge://flags",
        "file:///sdcard/instagram.com", "data:text/html,instagram.com", "javascript:alert(1)",
        "content://instagram.com/a", "mailto:me@instagram.com", "ftp://instagram.com", "https://", "http:///a",
        "localhost:8080", "192.168.0.1", "http://192.168.0.1/instagram.com", "[::1]:80", "https://[2001:db8::1]/"
    )

    @Test fun hostOf_neverThrows() {
        val random = Random(37)
        val pieces = listOf("instagram", ".", "..", "com", ":", "/", "//", "https", "@", "?", "#", "\\", " ", "\u00A0",
            "\u2026", "\u200F", "\uD83D", "\uDE00", "xn--", "xn--a", "-", "_", "é", "ß", "\u3002", "\u0000", "[", "]", "%2e",
            "a".repeat(64))
        repeat(50_000) {
            val text = List(random.nextInt(1, 9)) { pieces.random(random) }.joinToString("")
            val host = SiteRules.hostOf(text)
            if (host != null) assertEquals("not stable for <$text>", host, SiteRules.hostOf(host))
        }
    }

    // ─── blockedAppFor: which sites match ───────────────────────────────────

    @Test fun blocks_theSiteAndItsSubdomains() {
        listOf("instagram.com", "m.instagram.com", "a.b.instagram.com")
            .forEach { assertEquals(it, instagram, blockedApp(it, instagram)) }
        listOf("reddit.com", "old.reddit.com", "new.reddit.com", "i.redd.it")
            .forEach { assertEquals(it, "com.reddit.frontpage", blockedApp(it, "com.reddit.frontpage")) }
        listOf("facebook.com", "m.facebook.com", "mbasic.facebook.com", "lite.facebook.com", "fb.watch")
            .forEach { assertEquals(it, "com.facebook.katana", blockedApp(it, "com.facebook.katana")) }
        listOf("x.com", "twitter.com", "mobile.twitter.com")
            .forEach { assertEquals(it, "com.twitter.android", blockedApp(it, "com.twitter.android")) }
        listOf("youtube.com", "m.youtube.com", "youtu.be", "youtube-nocookie.com")
            .forEach { assertEquals(it, youtube, blockedApp(it, youtube)) }
    }

    @Test fun allows_hostsThatOnlyLookLikeTheSite() =
        listOf("notinstagram.com", "instagram.com.evil.example", "instagram.co", "instagram.org", "com", "instagram",
            "my-instagram.com", "example.com")
            .forEach { assertNull(it, blockedApp(it, instagram)) }

    @Test fun allows_hostsThatEndLikeAShortDomain() =
        listOf("netflix.com", "xx.com", "fedex.com", "at.me", "chat.me")
            .forEach { assertNull(it, blockedApp(it, "com.twitter.android", "org.telegram.messenger", "com.facebook.orca")) }

    @Test fun allows_sitesOfAppsThatAreNotBlocked() {
        assertNull(blockedApp("reddit.com", instagram))
        assertNull(blockedApp("instagram.com"))
    }

    @Test fun allows_everyOtherGoogleSiteWhenYouTubeIsBlocked() =
        listOf("google.com", "mail.google.com", "docs.google.com", "accounts.google.com", "google.co.uk")
            .forEach { assertNull(it, blockedApp(it, youtube, youtubeMusic)) }

    @Test fun givesASharedDomainToTheAppOfItsSubdomain() {
        assertNull(blockedApp("music.youtube.com", youtube))
        assertEquals(youtubeMusic, blockedApp("music.youtube.com", youtubeMusic))
        assertNull(blockedApp("youtube.com", youtubeMusic))
        assertNull(blockedApp("studio.youtube.com", youtube))
        assertNull(blockedApp("tv.youtube.com", youtube))
        assertNull(blockedApp("business.facebook.com", "com.facebook.katana"))
        assertNull(blockedApp("cooking.nytimes.com", "com.nytimes.android"))
        assertNull(blockedApp("fantasy.espn.com", "com.espn.score_center"))
    }

    @Test fun blocksTheAmazonStoreButNoOtherAmazonSite() {
        listOf("amazon.com", "amazon.co.uk", "amazon.de", "amazon.co.jp")
            .forEach { assertEquals(it, amazon, blockedApp(it, amazon)) }
        listOf("music.amazon.com", "aws.amazon.com", "console.aws.amazon.com", "read.amazon.co.uk", "sellercentral.amazon.de",
            "primevideo.com")
            .forEach { assertNull(it, blockedApp(it, amazon)) }
    }

    @Test fun leavesSitesOpenWhenOnlyThePathWouldTellThemApart() {
        assertNull(blockedApp("bbc.co.uk", "bbc.mobile.news.uk", "bbc.mobile.news.ww"))
        assertNull(blockedApp("accounts.spotify.com", "com.spotify.music"))
        assertEquals("com.spotify.music", blockedApp("open.spotify.com", "com.spotify.music"))
    }

    // ─── blockedAppFor: apps that share a site ──────────────────────────────

    @Test fun blockList_blocksASharedSiteWhenEitherAppIsListed() {
        assertEquals(tiktok, blockedApp("vm.tiktok.com", tiktok))
        assertEquals(tiktokAsia, blockedApp("tiktok.com", tiktokAsia))
        assertEquals("com.facebook.lite", blockedApp("m.facebook.com", "com.facebook.lite"))
    }

    @Test fun allowList_opensASharedSiteWhenEitherAppIsListed() {
        assertNull(blockedApp("tiktok.com", tiktok, mode = BlockMode.ALLOW_SELECTED))
        assertNull(blockedApp("tiktok.com", tiktokAsia, mode = BlockMode.ALLOW_SELECTED))
    }

    @Test fun allowList_blocksKnownSitesOfUnlistedAppsAndNothingElse() {
        val browser = "com.android.chrome"
        assertEquals(instagram, blockedApp("instagram.com", browser, mode = BlockMode.ALLOW_SELECTED))
        listOf("example.com", "google.com", "wikipedia.org", "aws.amazon.com", "bbc.co.uk")
            .forEach { assertNull(it, blockedApp(it, browser, mode = BlockMode.ALLOW_SELECTED)) }
        assertNull(blockedApp("instagram.com", browser, instagram, mode = BlockMode.ALLOW_SELECTED))
    }

    @Test fun allowList_leavesTheSiteOfAnAppThePhoneDoesNotHave() {
        val browser = "com.android.chrome"
        fun blocked(host: String, vararg installed: String) =
            blockedApp(host, browser, mode = BlockMode.ALLOW_SELECTED, installed = installed.toSet())
        assertNull(blocked("instagram.com"))
        assertEquals(instagram, blocked("instagram.com", instagram))
        // Few phones have every app of a shared site.
        assertEquals(tiktokAsia, blocked("tiktok.com", tiktokAsia))
        assertNull(blockedApp("tiktok.com", tiktok, mode = BlockMode.ALLOW_SELECTED, installed = setOf(tiktokAsia)))
    }

    @Test fun blockList_blocksTheSiteEvenWithoutTheApp() {
        assertEquals(instagram, blockedApp("instagram.com", instagram, installed = emptySet()))
    }

    @Test fun hasSite_knowsWhichAppsHaveOne() {
        assertTrue(SiteRules.hasSite(instagram))
        assertFalse(SiteRules.hasSite("com.example.notes"))
    }
}
