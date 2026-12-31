package com.andebugulin.nfcguard

import java.net.IDN

/**
 * Which app a website belongs to, so a blocked app stays blocked in a browser.
 * Only hosts are compared. A path never changes the answer.
 */
object SiteRules {

    /**
     * The sites of each app. Package names were checked on Google Play, and against the site's own
     * `/.well-known/assetlinks.json` where it publishes one. A site stays out when its host also
     * serves unrelated things and only the path tells them apart: bbc.co.uk also has Bitesize,
     * iPlayer, Sounds and Weather.
     */
    private val DOMAINS_BY_APP: Map<String, List<String>> = mapOf(
        // Social
        "com.instagram.android" to listOf("instagram.com"),
        "com.instagram.lite" to listOf("instagram.com"),
        "com.instagram.barcelona" to listOf("threads.com", "threads.net"),
        "com.facebook.katana" to listOf("facebook.com", "fb.com", "fb.watch"),
        "com.facebook.lite" to listOf("facebook.com", "fb.com", "fb.watch"),
        "com.facebook.pages.app" to listOf("business.facebook.com"),
        "com.zhiliaoapp.musically" to listOf("tiktok.com"),
        "com.ss.android.ugc.trill" to listOf("tiktok.com"),
        "com.zhiliaoapp.musically.go" to listOf("tiktok.com"),
        "com.tiktok.lite.go" to listOf("tiktok.com"),
        "com.twitter.android" to listOf("x.com", "twitter.com"),
        "com.reddit.frontpage" to listOf("reddit.com", "redd.it"),
        "com.snapchat.android" to listOf("snapchat.com"),
        "com.pinterest" to listOf("pinterest.com", "pin.it"),
        "com.linkedin.android" to listOf("linkedin.com"),
        "com.tumblr" to listOf("tumblr.com"),
        "xyz.blueskyweb.app" to listOf("bsky.app"),
        "org.joinmastodon.android" to listOf("mastodon.social"),
        "com.quora.android" to listOf("quora.com"),
        "com.ninegag.android.app" to listOf("9gag.com"),
        "com.imgur.mobile" to listOf("imgur.com"),

        // Messages
        "com.facebook.orca" to listOf("messenger.com", "m.me"),
        "com.discord" to listOf("discord.com", "discord.gg", "discordapp.com"),
        "com.whatsapp" to listOf("whatsapp.com", "wa.me"),
        "com.whatsapp.w4b" to listOf("whatsapp.com", "wa.me"),
        "org.telegram.messenger" to listOf("telegram.org", "telegram.me", "t.me"),
        // The build telegram.org offers for download. It is not on Google Play.
        "org.telegram.messenger.web" to listOf("telegram.org", "telegram.me", "t.me"),
        "org.thunderdog.challegram" to listOf("telegram.org", "telegram.me", "t.me"),

        // Video and music
        "com.google.android.youtube" to listOf("youtube.com", "youtu.be", "youtube-nocookie.com"),
        "com.google.android.apps.youtube.music" to listOf("music.youtube.com"),
        "com.google.android.apps.youtube.creator" to listOf("studio.youtube.com"),
        "com.google.android.apps.youtube.unplugged" to listOf("tv.youtube.com"),
        "com.google.android.apps.youtube.kids" to listOf("youtubekids.com"),
        "tv.twitch.android.app" to listOf("twitch.tv"),
        "com.netflix.mediaclient" to listOf("netflix.com"),
        "com.disney.disneyplus" to listOf("disneyplus.com"),
        "com.hulu.plus" to listOf("hulu.com"),
        "com.amazon.avod.thirdpartyclient" to listOf("primevideo.com"),
        "com.wbd.stream" to listOf("hbomax.com", "max.com"),
        "com.spotify.music" to listOf("open.spotify.com"),

        // Shopping
        "com.amazon.mShop.android.shopping" to listOf(
            "amazon.com", "amazon.ae", "amazon.ca", "amazon.co.jp", "amazon.co.uk", "amazon.co.za",
            "amazon.com.au", "amazon.com.be", "amazon.com.br", "amazon.com.mx", "amazon.com.tr",
            "amazon.de", "amazon.eg", "amazon.es", "amazon.fr", "amazon.ie", "amazon.in", "amazon.it",
            "amazon.nl", "amazon.pl", "amazon.sa", "amazon.se", "amazon.sg"
        ),
        "com.ebay.mobile" to listOf(
            "ebay.com", "ebay.at", "ebay.ca", "ebay.ch", "ebay.co.uk", "ebay.com.au", "ebay.com.hk",
            "ebay.com.my", "ebay.com.sg", "ebay.de", "ebay.es", "ebay.fr", "ebay.ie", "ebay.it",
            "ebay.nl", "ebay.pl"
        ),
        "com.einnovation.temu" to listOf("temu.com"),
        "com.zzkko" to listOf(
            "shein.com", "shein.co.uk", "shein.com.co", "shein.com.hk", "shein.com.mx", "shein.se", "shein.tw"
        ),
        "com.alibaba.aliexpresshd" to listOf("aliexpress.com", "aliexpress.us"),
        "com.etsy.android" to listOf("etsy.com"),

        // Games
        "com.roblox.client" to listOf("roblox.com"),
        "com.chess" to listOf("chess.com"),
        "org.lichess.mobileV2" to listOf("lichess.org"),

        // Dating
        "com.tinder" to listOf("tinder.com"),
        "com.bumble.app" to listOf("bumble.com"),
        "com.okcupid.okcupid" to listOf("okcupid.com"),
        "com.badoo.mobile" to listOf("badoo.com"),
        "com.grindrapp.android" to listOf("grindr.com"),
        "com.pof.android" to listOf("pof.com"),
        "com.match.android.matchmobile" to listOf("match.com"),

        // News and sport
        "com.nytimes.android" to listOf("nytimes.com"),
        "com.nytimes.cooking" to listOf("cooking.nytimes.com"),
        "com.cnn.mobile.android.phone" to listOf("cnn.com"),
        "bbc.mobile.news.ww" to listOf("bbc.com"),
        "bbc.mobile.news.uk" to listOf("bbc.com"),
        "com.foxnews.android" to listOf("foxnews.com"),
        "com.washingtonpost.android" to listOf("washingtonpost.com"),
        "com.guardian" to listOf("theguardian.com"),
        "com.espn.score_center" to listOf("espn.com"),
        "com.espn.fantasy.lm.football" to listOf("fantasy.espn.com")
    )

    private val APPS_BY_DOMAIN: Map<String, List<String>> = DOMAINS_BY_APP.entries
        .flatMap { (app, domains) -> domains.map { it to app } }
        .groupBy({ it.first }, { it.second })

    /** Subdomains of these are other products, such as music.amazon.com and aws.amazon.com. */
    private val WITHOUT_SUBDOMAINS: Set<String> =
        DOMAINS_BY_APP.getValue("com.amazon.mShop.android.shopping").toSet()

    private val WEB_SCHEME = Regex("^(view-source:)?https?://", RegexOption.IGNORE_CASE)
    private val PORT = Regex(":\\d*$")
    private val LABEL = Regex("[a-z0-9_-]{1,63}")

    /**
     * The host in the text of an address bar, in lowercase ASCII without "www.", or null when the
     * text is not an address: search words, an internal page such as about:blank, or a host cut
     * short by an ellipsis.
     */
    fun hostOf(addressText: CharSequence): String? {
        // Direction marks and other invisible characters.
        val text = addressText.filterNot { it.category == CharCategory.FORMAT }.trim()
        val address = text.takeWhile { !it.isWhitespace() }.toString()
        val scheme = WEB_SCHEME.find(address)?.value.orEmpty()
        val after = text.drop(address.length)
        // Chrome adds a warning after ". ", and Firefox its hint. Yandex adds the title after a
        // no-break space. Other words after an address without a scheme mean a search.
        if (scheme.isEmpty() && after.isNotEmpty() && !address.endsWith('.') && after.first() != '\u00A0') return null

        val authority = address.drop(scheme.length).takeWhile { it !in "/?#\\" }
        val shown = (if (scheme.isEmpty()) authority else authority.substringAfterLast('@'))
            .replace(PORT, "")
            .removePrefix("\u2026.")
        val host = try {
            IDN.toASCII(shown, IDN.ALLOW_UNASSIGNED)
        } catch (_: IllegalArgumentException) {
            return null
        }.lowercase().removeSuffix(".").removePrefix("www.")
        val labels = host.split('.')
        return host.takeIf {
            labels.size > 1 && labels.all(LABEL::matches) && labels.last().first() in 'a'..'z'
        }
    }

    /**
     * The blocked app whose site [host] is, or null when the site stays open.
     *
     * Apps can share a site, as the TikTok apps do. One blocked app is enough under BLOCK_SELECTED.
     * Under ALLOW_SELECTED every unlisted app counts as blocked, so one allowed app keeps the site
     * open. So does having none of its apps: nobody left out an app this phone does not have.
     */
    fun blockedAppFor(
        host: String, blockMode: BlockMode, isBlocked: (String) -> Boolean, isInstalled: (String) -> Boolean
    ): String? {
        val apps = appsFor(host)
        return when (blockMode) {
            BlockMode.BLOCK_SELECTED -> apps.firstOrNull(isBlocked)
            BlockMode.ALLOW_SELECTED -> if (apps.all(isBlocked)) apps.firstOrNull(isInstalled) else null
        }
    }

    /** Whether blocking [app] blocks any site too. */
    fun hasSite(app: String): Boolean = app in DOMAINS_BY_APP

    /** The most specific site wins, so music.youtube.com belongs to YouTube Music alone. */
    private fun appsFor(host: String): List<String> {
        val domain = generateSequence(host) { it.substringAfter('.', "").ifEmpty { null } }
            .firstOrNull { it in APPS_BY_DOMAIN } ?: return emptyList()
        if (domain != host && domain in WITHOUT_SUBDOMAINS) return emptyList()
        return APPS_BY_DOMAIN.getValue(domain)
    }
}
