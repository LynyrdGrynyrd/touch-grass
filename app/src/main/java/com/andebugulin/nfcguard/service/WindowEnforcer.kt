package com.andebugulin.nfcguard.service

import android.accessibilityservice.AccessibilityService
import android.app.ActivityManager
import android.content.Context
import android.graphics.Point
import android.graphics.Rect
import android.graphics.Region
import android.graphics.RegionIterator
import android.hardware.display.DisplayManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.annotation.MainThread
import androidx.core.util.valueIterator
import com.andebugulin.nfcguard.BlockDecider
import com.andebugulin.nfcguard.Box
import com.andebugulin.nfcguard.ScreenWindow
import com.andebugulin.nfcguard.WindowPlan
import com.andebugulin.nfcguard.WindowPlanner
import com.andebugulin.nfcguard.WindowPlanner.isInView
import com.andebugulin.nfcguard.data.AppLogger
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The phone rings or dials, or someone is talking on it or in an app. */
internal fun Context.isCallOn() = getSystemService(AudioManager::class.java).mode != AudioManager.MODE_NORMAL

/**
 * Keeps blocked apps out of sight on every display, from the list of open windows.
 *
 * One look reads the windows, covers what is blocked and only then goes Home, without letting go of
 * the main thread. So HOME always answers what is on the screen now, never an event from before.
 * [BlockerService] asks for a look after every window event. Lives as long as the accessibility
 * service is bound.
 */
@MainThread
internal class WindowEnforcer(
    private val service: AccessibilityService,
    private val requestCheck: () -> Unit,
    watchContent: (Boolean) -> Unit,
    readAddress: (AccessibilityWindowInfo, browser: String) -> AddressBar.Reading? =
        { window, browser -> window.rootOnly()?.let { AddressBar.read(it, browser) } }
) {
    /** What one look at the screen led to. */
    data class Look(
        /** Blocked apps in view, the one in use first. */
        val blocked: List<String>,
        /** Everything blocked is covered or on its way out. */
        val applied: Boolean,
        /** HOME was sent for an app that has only just come into view, so nobody has read the cover yet. */
        val sentHome: Boolean,
        /** An allowed app is in view, not counting home screens, or a call is opening, rings or is on. */
        val otherApp: Boolean,
        /** Look again after this long, even if no window changes. */
        val nextLook: Long,
        /** No app was found on the main display, so a blocked one may still be there. */
        val noApp: Boolean,
        /** Find out which app is in front: the list has had none for a while, or still has one that was sent Home. */
        val askUsage: Boolean
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val screenReader = service.getSystemService(AccessibilityManager::class.java)
    private val covers = BlockCovers(service, onTouch = {
        quiet?.touched(SystemClock.elapsedRealtime())
        requestCheck()
    })
    /** The first cover has been up, or [BlockCovers.warmUp] has done its part. */
    private var warm = false
    private val cards = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) CardCovers(service) else null
    /** Remembers the last HOME, whoever sent it. */
    val home = ForceCloseEnforcer(service)
    private val pages = WebPages(service, scope, requestCheck, watchContent, readAddress, ::stopNodeEvents)

    /** Whose window is whose. Android sends the name with an event, once the window comes into view. */
    private val owners = object : LinkedHashMap<Int, String>(64, .75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<Int, String>) = size > 200
    }
    private class Nameless(val since: Long) {
        var askedAt = since
        var tries = 0
        var asking = false

        /** An app that has not drawn yet may answer soon. One that stays silent must not keep us busy. */
        fun untilAsking(now: Long) =
            askedAt + (if (tries < MAX_NAME_TRIES) NAME_WAIT_MS else SAFETY_CHECK_MS) - now
    }
    private val nameless = HashMap<Int, Nameless>()

    /** How far up and left of its real place a pop-up is [listed]. */
    private class Shadow(val listed: Box, val x: Int, val y: Int)
    private val shadows = HashMap<Int, Shadow>()

    private class Closing(val at: Long, val tries: Int, val area: List<Box>)
    private val closing = HashMap<Int, Closing>()

    /** Since when the list has had no app, though one could be seen. */
    private var noAppSince: Long? = null

    /**
     * The last list that had an app. Below a window that takes all touches, such as "isn't responding", Android
     * lists neither apps nor what lies between and above them. Until something [moved], they are where they were.
     */
    private class LastApps(val windows: List<AccessibilityWindowInfo>, val screen: Box, private val listed: List<ScreenWindow>) {
        val apps = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && !it.isInPictureInPictureMode }
        var moved = false
        /** Apps that were just opening when these went out of the list, maybe beside them. */
        val joining = HashSet<String>()

        /** These apps are where they were. */
        fun hasAll(shown: List<ScreenWindow>) = shown.all { app -> listed.any { it.id == app.id && it.area == app.area } }

        /** Android can list an app for a moment after another one has come over it. */
        fun inView() = apps.filter { app -> listed.first { it.id == app.id }.run { isInView(listed) } }.map { it.id }
    }
    private var lastApps: LastApps? = null
    /** When an app reported a window that the list does not have yet. */
    private val opened = HashMap<Int, Long>()

    /** A blocked app that was covered in place because it shared the screen with an allowed one. */
    private class Shared(val size: Long) {
        /** Once it is alone, the allowed app has until then to come back. */
        var until = Long.MAX_VALUE
    }
    private val shared = HashMap<Int, Shared>()

    private var leaving: Int? = null
    private val stuck = HashSet<Int>()

    /** How long another app has had the focus. An app that opens slowly has nothing in focus for a while. */
    private class OutOfFocus {
        private var counted = 0L
        private var since: Long? = null

        fun update(now: Long, inUseElsewhere: Boolean) {
            since?.let { counted += now - it }
            since = now.takeIf { inUseElsewhere }
        }

        val left get() = counted >= OUT_OF_FOCUS_MS
        fun untilLeft() = if (left || since == null) null else OUT_OF_FOCUS_MS - counted
    }
    private val outOfFocus = HashMap<Int, OutOfFocus>()

    /** A blocked app that is alone in view. HOME waits until nothing else is going on. */
    private class Quiet(val app: String, val seen: Long, val system: Set<Int>) {
        private var since = seen
        /** After a check without HOME, when another one is worth it although nothing has moved. */
        var again = 0L
        var windows = emptyList<ScreenWindow>()

        fun moved(now: Long) {
            since = now
            again = 0L
        }

        /** The person is using the cover. HOME for a sound comes no later for that, so [untilDue] must stay the same. */
        fun touched(now: Long) {
            since = maxOf(since, now - QUIET_MS)
        }

        fun untilDue(now: Long) = (maxOf(since + QUIET_MS, again) - now).coerceAtLeast(0L)
        fun untilRested(now: Long) = (since + REST_MS - now).coerceAtLeast(0L)
    }
    private var quiet: Quiet? = null

    /**
     * Another app may be opening, or a call. Until that is over, no cover gets its words or moves its picture: on a
     * slow phone that takes so long that both the app and the end of our cover come later.
     */
    private class Moves {
        private var windows = emptyList<ScreenWindow>()
        private var since = 0L
        private var over = 0L
        private var ringsUntil = 0L

        fun look(seen: List<ScreenWindow>, now: Long) {
            val windows = withoutOurs(seen)
            if (windows == this.windows) return
            if (windows.any { new -> new.kind == ScreenWindow.Kind.SYSTEM && this.windows.none { it.id == new.id } }) ringsUntil = 0L
            this.windows = windows
            // Some windows never rest, such as one that the person drags.
            if (now >= over) since = now
            // While one app makes way for another, none has the focus.
            over = now + if (windows.any { it.focused }) SETTLE_MS else NO_FOCUS_MS
        }

        /** The list will have it in a moment. */
        fun opens(now: Long) {
            if (now >= over) since = now
            over = now + NO_FOCUS_MS
        }

        fun rings(now: Long) {
            ringsUntil = now + POP_UP_MS
        }

        fun untilOver(now: Long) = (maxOf(minOf(over, since + MAX_MOVES_MS), ringsUntil) - now).coerceAtLeast(0L)
    }
    private val moves = Moves()

    /**
     * What plays, and since when. Android gives every player a number and does not say which app it belongs to.
     * Null while we don't listen.
     */
    private var playing: Map<AudioPlaybackConfiguration, Long>? = null
    private val playback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) {
            val known = playing ?: return
            val now = SystemClock.elapsedRealtime()
            playing = configs.associateWith { known[it] ?: now }
            val check = now + SOUND_START_MS
            quiet?.takeIf { it.again > check && configs.any { player -> player.isMedia && player !in known } }?.let {
                it.again = check
                requestCheck()
            }
        }
    }
    /** What has started since then can be the sound of the blocked app in view. */
    private var ownSoundFrom = 0L
    /** Since when nothing blocked has been in view. Null while something may be. */
    private var clearSince: Long? = null

    /**
     * A call or the emergency dialer is opening: in this window, or in a pop-up if that is null.
     * @param before the windows that were there already, if another one can turn out to be it.
     */
    private class Call(val window: Int?, var until: Long, private val before: Set<Int>? = null) {
        /** For as long the list can be behind while usage events already have the phone app in front. */
        val latest = until + LATE_LIST_MS
        var listed = false
        fun canBe(window: Int) = window == this.window || before != null && window !in before
    }
    private var call: Call? = null
    /** Android's dialog about an app that has crashed or hangs. */
    private var errorDialog: Int? = null
    /** A window of the phone app that may be a call, or just one more dialog next to a blocked app. */
    private var maybeCall: Call? = null
    private var clearedForPhoneApp: Long? = null
    private var dialers = emptySet<String>()
    private var lastList = emptyList<AccessibilityWindowInfo>()

    /** @param at when it happened, on the clock that stops in deep sleep. The main thread may hear of it much later. */
    fun observed(window: Int, app: String, activity: String?, at: Long = SystemClock.uptimeMillis()) {
        val owner = pages.ownerOf(app, activity, known = owners[window])
        owners[window] = owner
        if (app == "android" && activity in ERROR_DIALOGS) errorDialog = window
        if (app != service.packageName) {
            home.overtakenBy(owner)
            // Another app may be opening, and the list can be 450 ms behind.
            quiet?.takeIf { it.app != owner }?.moved(SystemClock.elapsedRealtime())
            if (lastApps != null && !isSystemPanel(owner)) opened[window] = SystemClock.elapsedRealtime()
        }
        val age = SystemClock.uptimeMillis() - at
        // Nothing may lie over a call or the emergency dialer, and the list can be 450 ms behind.
        if (isPhoneApp(app) && age < CALL_WAIT_MS && lastList.none { it.id == window }) {
            val now = SystemClock.elapsedRealtime()
            moves.opens(now)
            // Up to Android 12L an app that starts first reports the picture that Android shows meanwhile. It is never
            // listed, but the next window is, sometimes before it reports itself. Later versions hold an event back
            // until they list its window.
            val before = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU)
                owners.keys + lastList.map { it.id } else null
            val opening = Call(window, now - age + CALL_WAIT_MS, before)
            if (isOneMoreDialog(now)) {
                maybeCall = opening
                return
            }
            call = opening
            lastApps?.moved = true
            clearedForPhoneApp = now
            covers.uncover()
            quiet = null
        }
    }

    /** The volume panel, the power menu and the like. They take no app's place, and the list can be 450 ms behind. */
    private fun isSystemPanel(app: String) = app == "com.android.systemui"

    private fun isPhoneApp(app: String?) = app in BlockDecider.CALL_APPS || app in dialers

    /** In split screen, opening dialogs in the phone app would show the blocked app beside it again and again. */
    private fun isOneMoreDialog(now: Long) =
        clearedForPhoneApp?.let { now - it < PHONE_APP_REST_MS } ?: false &&
            lastList.any { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && isPhoneApp(owners[it.id]) } &&
            !service.isCallOn()

    /** The phone rings or dials. Its window may come a moment later, and the covers would lie above it. */
    fun callStarts() {
        val now = SystemClock.elapsedRealtime()
        if (call.let { it == null || it.until <= now }) {
            call = maybeCall?.takeIf { now < it.until } ?: Call(window = null, until = now + RING_WAIT_MS)
        }
        covers.uncover()
        moves.rings(now)
        home.overtakenBy(null)
        quiet = null
        lastApps?.moved = true
    }

    fun contentChanged(window: Int) = pages.contentChanged(window)

    /**
     * @param inFront the apps in front according to usage events, or null if they were not asked.
     *   Counts only as long as [Look.askUsage] holds.
     * @param visiting names the app of a gentle visit, given the apps in view, or null while that is unclear.
     * @return null when Android has no window list for us, so the caller must look some other way.
     */
    fun enforce(
        rule: BlockDecider.Rule,
        phone: PhonePackages.Found,
        locked: Boolean,
        inFront: List<String>?,
        visiting: (inView: Set<String>?) -> String?,
        reason: (app: String) -> BlockReason?
    ): Look? {
        // Android may have a newer list than the one it has told us about.
        if (inFront != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) service.clearCache()
        val shown = read()
        val known = lastList.mapTo(HashSet()) { it.id }
        lastList = shown
        dialers = phone.dialers
        if (shown.isEmpty()) {
            clear(forgetHome = false)
            return null
        }
        val now = SystemClock.elapsedRealtime()
        val screen = screen()
        val exempt = phone.launchers + phone.essential
        fun AccessibilityWindowInfo.named() = toScreenWindow(owners[id]?.let { pages.appBehind(it, rule, exempt) })
        // We close a blocked picture-in-picture window ourselves, so it does not stay where it was.
        fun AccessibilityWindowInfo.isBlocked() = named().app?.let { BlockDecider.blocks(rule, it, exempt) } == true
        val inList = shown.map { it.named() }
        moves.look(inList, now)
        val noApp = inList.none { it.kind == ScreenWindow.Kind.APP && !it.pip && it.display == ScreenWindow.MAIN_DISPLAY }
        val hidden = noApp && WindowPlanner.isHidden(inList, screen, exempt)
        // While the notification shade closes it still takes every touch. Android then lists no app but the one that has
        // the focus again, not the other half of a split screen or the divider.
        val filled = inList.filter { it.kind == ScreenWindow.Kind.SYSTEM && it.display == ScreenWindow.MAIN_DISPLAY }
            .flatMap { it.area }.fold(listOf(screen)) { left, box -> left.flatMap { it - box } }.isEmpty()
        val couldBeSeen = noApp && !locked && !hidden
        noAppSince = if (couldBeSeen) noAppSince ?: now else noAppSince?.takeIf { hidden }
        val askUsage = noAppSince?.let { now - it >= NO_APP_WAIT_MS } ?: false
        opened.values.removeAll { now - it >= CALL_WAIT_MS }
        opened.keys.removeAll(shown.mapTo(HashSet()) { it.id })
        val leftOut = filled && !noApp && lastApps?.let { last ->
            !last.moved && last.screen == screen && last.hasAll(inList.filter { it.kind == ScreenWindow.Kind.APP && it.display == ScreenWindow.MAIN_DISPLAY })
        } == true
        if (!noApp && !leftOut) lastApps = LastApps(shown.filter { it.staysBelow() }, screen, inList.filter { it.display == ScreenWindow.MAIN_DISPLAY })
        else lastApps?.let { last ->
            fun isBlocked(app: String) = app != visiting(null) &&
                BlockDecider.blocks(rule, pages.appBehind(app, rule, exempt), exempt)
            val newcomers = opened.keys.filter { window -> last.windows.none { it.id == window } }.mapNotNull { owners[it] }
            if (last.apps.any { it.id in known }) last.joining += newcomers
            // If a blocked app opens instead, what is covered may stay covered until usage events know more.
            if (locked || last.screen != screen || !newcomers.all(::isBlocked) ||
                inFront != null && !last.agreesWith(inFront, phone.launchers)) last.moved = true
        }
        val onTop = inList.find {
            it.kind == ScreenWindow.Kind.SYSTEM && it.focused && it.display == ScreenWindow.MAIN_DISPLAY
        }
        val takesAllTouches = couldBeSeen && onTop != null && !WindowPlanner.isFilled(inList, screen)
        // Without a name it can still be an alarm of some app, and our overlay would lie above that. So it would above
        // some of Android's dialogs, and above all of them up to Android 9.
        val coverBelow = (hidden && onTop?.app != null || takesAllTouches && onTop?.id == errorDialog &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) && canCoverBelowSystem()
        val below = lastApps?.takeIf { (takesAllTouches || coverBelow || leftOut) && !it.moved }?.windows.orEmpty()
            .filter { last -> shown.none { it.id == last.id } && !(last.isInPictureInPictureMode && last.isBlocked()) }
        val listed = shown + below
        val seen = withoutShadows(listed, inList + below.map { it.named().run { copy(layer = layer - BELOW_ALL) } })
        // The window on top is no bar at the edge of the screen. It can hide an app that still has its place.
        val around = if (below.isEmpty()) seen else seen.filterNot { it.id == onTop?.id }
        val hidingTheFocus = WindowPlanner.outOfFocus(around, emptySet())
        outOfFocus.keys.retainAll(WindowPlanner.outOfFocus(around, outOfFocus.keys))
        for (id in outOfFocus.keys + hidingTheFocus) {
            outOfFocus.getOrPut(id, ::OutOfFocus).update(now, id in hidingTheFocus)
        }
        // Otherwise a cover would come back over a call or the emergency dialer that the list does not have in front yet.
        call?.takeIf { call ->
            inFront.orEmpty().any { app -> isPhoneApp(app) && inList.none { it.app == app && !call.canBe(it.id) } }
        }?.let { it.until = maxOf(it.until, minOf(now + NO_APP_WAIT_MS, it.latest)) }
        val opening = call?.takeIf { now < it.until }
        // Until the window has a size, it may be a call that is about to fill the screen.
        val callInFront = opening != null && seen.any { window ->
            window.focused && opening.canBe(window.id) && isPhoneApp(owners[window.id]) && window.area.any { it.size > 0 }
        }
        if (callInFront || opening?.window == null &&
            shown.any { it.type == AccessibilityWindowInfo.TYPE_SYSTEM && it.id !in known }) opening?.listed = true
        val callFirst = opening != null && !opening.listed
        // From Android 13 on the event of a phone app comes once its window is listed, so there is nothing to ask.
        val callMissing = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU &&
            call?.let { !it.listed && now < it.latest } == true
        val left = outOfFocus.filterValues { it.left }.keys.let { if (callInFront) it + hidingTheFocus else it }
        // Without a place for it, it counts as the whole screen. Not if another app may be beside it.
        val unlisted = inFront?.singleOrNull()
            ?.takeIf { app -> couldBeSeen && askUsage && seen.none { it.app == app } && !mayHaveCompany(app, phone.launchers) }
            ?.let { ScreenWindow(UNLISTED, it, listOf(screen), layer = -1) }
        val windows = seen.map { window ->
            // Android makes a picture-in-picture window full size before it takes it away.
            closing[window.id]?.takeIf { !window.pip && !window.focused && now - it.at < CLOSE_WAIT_MS }
                ?.let { window.copy(pip = true, area = it.area) } ?: window
        } + listOfNotNull(unlisted)
        val apps = windows.filter { it.kind == ScreenWindow.Kind.APP }
        // It hides what is below if it is the notification shade, but maybe not if an app floats it. A smaller one
        // leaves enough free for a cover.
        val hiding = seen.filter { window -> !locked && window.kind == ScreenWindow.Kind.SYSTEM &&
            window.area.sumOf { it.size } * WindowPlanner.OPEN_FRACTION >= screen.size }
        findNames(listed, apps + hiding, now)
        val newest = nameless.values.maxOfOrNull { it.since }?.let { now - it }

        // A window without a name may belong to the visit, and an open notification shade hides every app.
        val unclear = apps.isEmpty() || newest != null && newest < NAME_LIMIT_MS
        val sites = pages.blocked(listed, windows, rule, exempt)
        val inView = apps.filter { it.id !in left }
        val visit = visiting(if (unclear) null
            else inView.mapNotNullTo(HashSet()) { it.app } + (sites - left).values.map { it.app })
        fun fullPlan(stay: Set<Int> = stuck, of: List<ScreenWindow> = windows) = WindowPlanner.plan(of, rule, screen,
            phone.launchers, phone.essential, phone.dialers, phone.chosen, visit, locked, stay, sites, left,
            animated = Build.VERSION.SDK_INT < Build.VERSION_CODES.P)
        fun plan(stay: Set<Int> = stuck) = if (callFirst) WindowPlan() else fullPlan(stay)
        var plan = plan()
        val otherApp = inView.any { !it.pip && it.app != null && it.app !in phone.launchers && it.app !in plan.blocked }
        shared.values.forEach { it.until = if (filled) Long.MAX_VALUE else minOf(it.until, now + SHARED_WAIT_MS) }
        shared.values.removeAll { it.until <= now }
        fun sizeOf(window: Int) = windows.first { it.id == window }.area.sumOf { it.size }
        // While the allowed app moves to the front, Android can leave it out for a moment, and give the focus to
        // the other one. HOME would close the allowed app. Not if the other one has taken its place.
        val waiting = plan.home?.let { home -> shared[home.window]?.takeIf { sizeOf(home.window) <= it.size * 1.1 } }
        if (waiting != null) plan = plan(stuck + shared.keys)
        else if (plan.home == null && otherApp) for (cover in plan.covers) shared[cover.window] = Shared(sizeOf(cover.window))
        val coveredWindows = plan.covers.mapTo(HashSet()) { it.window }
        stuck.retainAll(windows.mapTo(HashSet()) { it.id })
        closing.keys.retainAll(plan.dismiss.toSet())
        if (!callFirst && leaving !in coveredWindows) {
            // HOME can come before we know the window, from usage events. Or the app has gone on to its next window meanwhile.
            leaving = plan.home?.takeIf { home.sentFor(it.app) }?.window
            // While one app makes way for another there is none in the list. That does not tell whether it has left.
            // Below a window that takes all touches there never is one, but then usage events tell.
            val otherInFront = askUsage && !inFront.isNullOrEmpty() && inFront.none(home::sentFor)
            if (leaving == null && (!noApp || otherInFront)) home.forget()
        }
        // With the focus elsewhere, HOME has done its work, whatever the list says.
        plan.home?.takeIf { it.window == leaving && it.window !in outOfFocus && home.settling() == 0L }?.let {
            // Some pop-up windows survive HOME, and another HOME could close what has opened since. So only cover it in place.
            if (home.tries >= MAX_HOME_TRIES || !home.mayRepeat(inFront == null || inFront.firstOrNull() == it.app)) {
                stuck += it.window
                leaving = null
                home.forget()
                plan = plan()
            }
        }

        val nothingBlocked = plan.blocked.isEmpty() && visit == null && !callFirst && apps.none { it.app == null } && (locked || !noApp)
        // The notification shade and the power menu can be see-through, and only they know where. A dialog has round
        // corners and a margin.
        val belowSystem = if (!coverBelow || callFirst) emptyList() else below.mapTo(hashSetOf(UNLISTED)) { it.id }
            .let { ids -> fullPlan(stay = ids, of = windows.filter { it.id in ids }).covers }
        if (hidden) noAppSince = if (belowSystem.isEmpty()) null else noAppSince ?: now
        // Android 8.0 marks touches below any window of ours as obscured, and some apps then ignore them.
        val next = if (callFirst && Build.VERSION.SDK_INT > Build.VERSION_CODES.O) fullPlan().covers.filterNot { it.leaving }
            else plan.covers
        fun cover() = covers.show(next, belowSystem, explain = quiet?.let { now - it.seen >= EXPLAIN_MS } == true,
            sentHome = plan.home?.app?.takeIf(home::sentFor), calmIn = moves.untilOver(now), waiting = callFirst, reason)
        val complete = cover() || callFirst
        if (next.isNotEmpty()) warm = true
        // Not in this look: whoever started focus waits for it.
        if (!warm && nothingBlocked && !locked) scope.launch { warmUp() }
        // That can be see-through, and may lie over a call.
        fun isFloated(window: Int) = windows.any { it.id == window && it.kind == ScreenWindow.Kind.SYSTEM }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) cards?.show(
            // An app that the list leaves out can be in any of the windows it has reported.
            blocked = plan.covers.filter { it.host == null && !isFloated(it.window) }.flatMapTo(HashSet()) { cover ->
                if (cover.window == UNLISTED) owners.filterValues { it == cover.app }.keys.toList().takeLast(CardCovers.MAX)
                else listOf(cover.window)
            },
            isNew = { it !in known },
            keep = { id ->
                !locked && !isFloated(id) &&
                    owners[id]?.let { pages.appBehind(it, rule, exempt) }?.let { it != visit && BlockDecider.blocks(rule, it, exempt) } == true
            }
        )
        // What an app floats over others can't be covered, and may show what is below. Where that only counts as still
        // in its last place, an allowed app can have come since. So usage events have to name it first.
        val covered = complete && plan.home?.let { home ->
            !home.showsThrough || below.any { it.id == home.window } && !(askUsage && inFront != null)
        } == true
        listen(nothingBlocked, now)
        val untilQuiet = untilQuiet(plan.home?.app, seen, now)
        // With the focus elsewhere, HOME has done its work, whatever the list says.
        val leavable = plan.home?.takeUnless { it.window == leaving && it.window in outOfFocus }
        // A short visit is chosen on the cover and waited for there, which takes longer. So does listening to it.
        val untilRested = quiet?.takeIf {
            covered && untilQuiet == 0L && reason(it.app)?.gentle != true && !screenReader.isTouchExplorationEnabled
        }?.untilRested(now)
        val rested = untilRested == 0L
        val sent = leavable?.takeIf { mayGoHome(it.app, covered, quiet = untilQuiet == 0L, rested, inFront) }?.let {
            leaving = it.window
            home.sendHome(it.app, stillInFront = inFront?.firstOrNull() == it.app).also { cover() }
        }
        // Usage events have the last word, so they are only worth asking if HOME waits for nothing else.
        val ask = inFront == null && sent == null &&
            leavable?.let { mayGoHome(it.app, covered, quiet = untilQuiet == 0L, rested, inFront = listOf(it.app)) } == true
        // After a check without HOME, only a change is worth another one soon, or a player that has just started and
        // is not heard yet. Some never are, such as that of a video without sound.
        val unheard = untilQuiet == 0L && newPlayers().any { now - it < UNHEARD_MS } && !newSound()
        val again = if (sent != null || unheard) QUIET_MS else untilRested?.takeIf { it > 0L } ?: SAFETY_CHECK_MS
        if (untilQuiet == 0L && !ask) quiet?.again = now + again
        plan.dismiss.forEach { id -> dismiss(listed.first { it.id == id }, windows.first { it.id == id }.area, now) }

        val waits = listOfNotNull(
            SAFETY_CHECK_MS,
            nameless.values.filterNot { it.asking }.minOfOrNull { it.untilAsking(now) },
            home.settling().takeIf { sent != null },
            untilQuiet?.let { if (ask) 0L else if (it == 0L) again else it },
            // The words are due. After HOME the check whether it has worked brings them.
            quiet?.takeIf { covered && home.tries == 0 }?.let { it.seen + EXPLAIN_MS - now }?.takeIf { it > 0 },
            outOfFocus.values.mapNotNull { it.untilLeft() }.minOrNull(),
            waiting?.let { it.until - now },
            opening?.takeIf { callFirst }?.let { it.until - now },
            NO_APP_WAIT_MS.takeIf { callMissing && !callFirst },
            CLOSE_WAIT_MS.takeIf { closing.values.any { it.tries < MAX_CLOSE_TRIES } },
            noAppSince?.let {
                if (!askUsage) it + NO_APP_WAIT_MS - now else if (inFront == null) 0L else NO_APP_WAIT_MS
            }
        )
        return Look(
            blocked = plan.blocked,
            applied = complete || sent != null && sent != ForceCloseEnforcer.HomeResult.FAILED,
            sentHome = sent == ForceCloseEnforcer.HomeResult.SENT && home.tries == 1 && !rested,
            otherApp = otherApp || opening != null || service.isCallOn(),
            nextLook = waits.min(),
            noApp = noApp && unlisted == null,
            askUsage = askUsage || ask || callMissing
        )
    }

    /**
     * An ordinary overlay can end the accessibility service on Samsung phones and gets stuck on Xiaomi's. That
     * would cost more than the gap it closes, so these stay without until it has been tried on real ones.
     */
    private fun canCoverBelowSystem() = setOf(Build.MANUFACTURER, Build.BRAND)
        .none { it.lowercase(Locale.ROOT) in setOf("samsung", "xiaomi", "redmi", "poco") } && Settings.canDrawOverlays(service)

    /** The keyboard goes with the focus. */
    private fun AccessibilityWindowInfo.staysBelow() = type != AccessibilityWindowInfo.TYPE_INPUT_METHOD &&
        type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY &&
        (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || displayId == ScreenWindow.MAIN_DISPLAY)

    /**
     * From Android 10 on usage events name every app in view. Before, only the one in use, even in split screen.
     * They name none while an app goes from one of its screens to the next.
     */
    private fun LastApps.agreesWith(inFront: List<String>, launchers: Set<String>): Boolean {
        val inUse = apps.find { it.isFocused } ?: apps.maxBy { it.layer }
        val due = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) emptyList() else inView().mapNotNull { owners[it] } - launchers
        return inFront.isEmpty() || apps.mapNotNull { owners[it.id] }.containsAll(inFront) && inFront.containsAll(due) &&
            (owners[inUse.id] in inFront || windows.any { it.type == AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER })
    }

    /** From Android 10 on usage events would name the other app too. */
    private fun mayHaveCompany(app: String, launchers: Set<String>): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return false
        val last = lastApps ?: return false
        val apps = last.apps.mapNotNull { owners[it.id] } + last.joining
        return app in apps && apps.any { it != app && it !in launchers }
    }

    /**
     * Send HOME now? With a window list, this is the only place that decides. HOME works a moment after we
     * send it and closes whatever is in front by then, and nothing takes it back.
     */
    private fun mayGoHome(app: String, covered: Boolean, quiet: Boolean, rested: Boolean, inFront: List<String>?): Boolean {
        // Without a cover the first one can't wait.
        if (!covered && home.tries == 0) return !service.isCallOn()
        // Behind a cover only its sound still reaches the person. But whatever moves there goes on too, and empties the
        // battery, so later it goes without a sound.
        return quiet && inFront?.firstOrNull() == app && !service.isCallOn() && (!covered || rested || newSound())
    }

    /** Sound from before the blocked app came up is not its own, or is one that HOME does not stop. */
    private fun newSound() = newPlayers().isNotEmpty() && service.getSystemService(AudioManager::class.java).isMusicActive

    /** Since when each of them plays. */
    private fun newPlayers() = playing.orEmpty().filter { (player, since) -> player.isMedia && since > ownSoundFrom }.values

    private val AudioPlaybackConfiguration.isMedia get() = audioAttributes.usage in MEDIA

    /** An app can be heard a moment before the list has its window, and for a moment after it has left. */
    private fun listen(nothingBlocked: Boolean, now: Long) {
        if (playing == null) service.getSystemService(AudioManager::class.java).run {
            registerAudioPlaybackCallback(playback, null)
            playing = activePlaybackConfigurations.associateWith { 0L }
        }
        if (nothingBlocked) {
            clearSince = clearSince ?: now
            return
        }
        if (clearSince?.let { now - it >= SOUND_LAG_MS } == true) ownSoundFrom = now - SOUND_LAG_MS
        clearSince = null
    }

    /**
     * It is quiet after [QUIET_MS] in which no window but ours came, went or changed, and no other app reported one.
     *
     * @param app the blocked app that is alone in view, or null if there is none.
     * @return how long until then, at least.
     */
    private fun untilQuiet(app: String?, seen: List<ScreenWindow>, now: Long): Long? {
        if (app == null) {
            quiet = null
            return null
        }
        val windows = withoutOurs(seen)
        val system = windows.filter { it.kind == ScreenWindow.Kind.SYSTEM }.mapTo(HashSet()) { it.id }
        val quiet = quiet?.takeIf { it.app == app } ?: Quiet(app, now, system).also { quiet = it }
        // Such as a notification that the person is about to tap.
        if (windows != quiet.windows || !quiet.system.containsAll(system)) quiet.moved(now)
        quiet.windows = windows
        return quiet.untilDue(now)
    }

    /** At the first look at something allowed after focus or our process has started. Later if the moment is a bad one. */
    private fun warmUp() {
        val opening = call?.let { SystemClock.elapsedRealtime() < it.until } == true
        if (warm || opening || service.isCallOn() || isOwnScreenInFront()) return
        warm = true
        covers.warmUp()
    }

    /** From the moment it is started, long before it has a window. On Android 8 the service alone counts as much. */
    private fun isOwnScreenInFront() = ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState).run {
        importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND && (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ||
            importanceReasonCode != ActivityManager.RunningAppProcessInfo.REASON_SERVICE_IN_USE)
    }

    fun clear(forgetHome: Boolean = true) {
        covers.clear()
        quiet = null
        pages.clear()
        if (forgetHome) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) cards?.clear()
            home.forget()
            if (playing != null) service.getSystemService(AudioManager::class.java).unregisterAudioPlaybackCallback(playback)
            playing = null
        }
        leaving = null
        stuck.clear()
        outOfFocus.clear()
        closing.clear()
        shared.clear()
        noAppSince = null
        lastApps = null
        opened.clear()
    }

    fun close() {
        clear()
        scope.cancel()
    }

    private fun read(): List<AccessibilityWindowInfo> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            service.windowsOnAllDisplays.valueIterator().asSequence().flatten().toList()
        } else service.windows

    private fun AccessibilityWindowInfo.toScreenWindow(app: String?): ScreenWindow {
        val kind = when (type) {
            AccessibilityWindowInfo.TYPE_APPLICATION -> ScreenWindow.Kind.APP
            AccessibilityWindowInfo.TYPE_INPUT_METHOD -> ScreenWindow.Kind.KEYBOARD
            AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER -> ScreenWindow.Kind.DIVIDER
            AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY,
            AccessibilityWindowInfo.TYPE_MAGNIFICATION_OVERLAY -> ScreenWindow.Kind.OWN
            else -> ScreenWindow.Kind.SYSTEM
        }
        return ScreenWindow(
            id, app, area(), layer, kind, isInPictureInPictureMode, isFocused,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) displayId else ScreenWindow.MAIN_DISPLAY
        )
    }

    private fun AccessibilityWindowInfo.area(): List<Box> {
        val rect = Rect()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Gesture strips and floating buttons are far smaller than the box around them.
            val region = Region().also(::getRegionInScreen)
            val parts = RegionIterator(region)
            return buildList { while (parts.next(rect)) add(rect.toBox()) }
        }
        getBoundsInScreen(rect)
        return listOf(rect.toBox())
    }

    /**
     * Android 9 and 10 list a free-floating window too far up and left, by the size of its shadow. That size is
     * up to the maker of the phone, so ask the app where its window really is.
     */
    private fun withoutShadows(listed: List<AccessibilityWindowInfo>, seen: List<ScreenWindow>): List<ScreenWindow> {
        if (Build.VERSION.SDK_INT !in Build.VERSION_CODES.P..Build.VERSION_CODES.Q) return seen
        val screen = screen()
        fun floats(window: ScreenWindow) = window.kind == ScreenWindow.Kind.APP && !window.pip &&
            window.area.all { it.right - it.left < screen.right && it.bottom - it.top < screen.bottom }
        shadows.keys.retainAll(seen.filter(::floats).mapTo(HashSet()) { it.id })
        return seen.map { window ->
            if (!floats(window)) return@map window
            val box = window.area.single()
            val last = shadows[window.id]
            if (last?.listed != box) {
                shadows[window.id] = Shadow(box, last?.x ?: 0, last?.y ?: 0)
                measureShadow(listed.first { it.id == window.id }, box)
            }
            val shadow = shadows.getValue(window.id)
            window.copy(area = listOf(Box(box.left + shadow.x, box.top + shadow.y, box.right + shadow.x, box.bottom + shadow.y)))
        }
    }

    private fun measureShadow(window: AccessibilityWindowInfo, listed: Box) = scope.launch {
        val real = withContext(Dispatchers.IO) { window.rootOnly()?.let { Rect().apply(it::getBoundsInScreen).toBox() } }
        // It may have moved or changed its size meanwhile. Then it is listed anew and measured again.
        if (real == null || real.size != listed.size || shadows[window.id]?.listed != listed) return@launch
        shadows[window.id] = Shadow(listed, real.left - listed.left, real.top - listed.top)
        requestCheck()
    }

    private fun Rect.toBox() = Box(left, top, right, bottom)

    @Suppress("DEPRECATION") // The replacement needs API 30 and a window context.
    private fun screen(): Box {
        val size = Point()
        service.getSystemService(DisplayManager::class.java).getDisplay(ScreenWindow.MAIN_DISPLAY).getRealSize(size)
        return Box(0, 0, size.x, size.y)
    }

    /**
     * Windows opened before we connected never sent their name. Asking for it means calling the app
     * itself, so wait for the event first and never ask on this thread: a frozen app takes seconds.
     */
    private fun findNames(listed: List<AccessibilityWindowInfo>, wanted: List<ScreenWindow>, now: Long) {
        val unknown = wanted.filter { it.app == null }.map { it.id }
        nameless.keys.retainAll(unknown.toSet())
        for (id in unknown) {
            val owner = nameless.getOrPut(id) { Nameless(now) }
            if (owner.asking || owner.untilAsking(now) > 0) continue
            owner.asking = true
            owner.askedAt = now
            owner.tries++
            val window = listed.first { it.id == id }
            scope.launch {
                val app = withContext(Dispatchers.IO) { window.rootOnly()?.packageName?.toString() }
                owner.asking = false
                stopNodeEvents()
                if (app != null) owners[id] = app
                if (app != null || owner.tries < MAX_NAME_TRIES) requestCheck()
            }
        }
    }

    /** The cover stays up until the picture-in-picture window has really gone. */
    private fun dismiss(window: AccessibilityWindowInfo, area: List<Box>, now: Long) {
        val last = closing[window.id]
        if (last != null && now - last.at < CLOSE_WAIT_MS) return
        closing[window.id] = Closing(now, (last?.tries ?: 0) + 1, area)
        AppLogger.log("SERVICE", "Closing a blocked picture-in-picture window")
        scope.launch {
            withContext(Dispatchers.IO) { window.rootOnly()?.performAction(AccessibilityNodeInfo.ACTION_DISMISS) }
            stopNodeEvents()
        }
    }

    /**
     * After any app content is read, Android keeps sending us every change on the screen so that a
     * cache of it stays correct. We always read afresh, so turn that off again.
     */
    fun stopNodeEvents() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) service.setCacheEnabled(false)
    }

    companion object {
        const val QUIET_MS = 1_000L
        /** By then the person has read the cover. */
        private const val REST_MS = 5_000L
        /** Window events do the work. This only catches one that Android failed to send. */
        private const val SAFETY_CHECK_MS = 5_000L
        private const val NAME_WAIT_MS = 100L
        private const val NAME_LIMIT_MS = 1_000L
        private const val MAX_NAME_TRIES = 10
        private const val CLOSE_WAIT_MS = 1_000L
        /** Longer than apps take to open or close. */
        private const val OUT_OF_FOCUS_MS = 500L
        private const val SHARED_WAIT_MS = 500L
        private const val CALL_WAIT_MS = 500L
        private const val LATE_LIST_MS = 1_000L
        private const val RING_WAIT_MS = 300L
        private const val PHONE_APP_REST_MS = 10_000L
        /** By then HOME has usually gone out, and the card explains it. */
        private const val EXPLAIN_MS = 1_500L
        private const val SOUND_LAG_MS = 1_000L
        /** A player reports its start before it can be heard. An app that opens with it is in the usage events by now. */
        private const val SOUND_START_MS = 200L
        private const val UNHEARD_MS = 5_000L
        private val MEDIA = setOf(AudioAttributes.USAGE_MEDIA, AudioAttributes.USAGE_GAME, AudioAttributes.USAGE_UNKNOWN)
        private const val MAX_HOME_TRIES = 2
        /**
         * While one app makes way for another, the list has none for up to 400 ms. By this time usage events
         * know that the first one has left, even if they come 300 ms late. Measured on Android 14 and 17.
         */
        private const val NO_APP_WAIT_MS = 200L
        /** Between two changes of the list while an app opens. */
        private const val SETTLE_MS = 300L
        /** An app that starts slowly takes this long to get the focus. Measured on Android 14 to 17. */
        private const val NO_FOCUS_MS = 1_500L
        private const val MAX_MOVES_MS = 3_000L
        /** From the first ring to the pop-up of the call. Measured on Android 16 and 17. */
        private const val POP_UP_MS = 2_000L
        /** Our own windows come and go above the others, which moves their layers. */
        private fun withoutOurs(seen: List<ScreenWindow>) =
            seen.filter { it.kind != ScreenWindow.Kind.OWN }.sortedBy { it.layer }.map { it.copy(layer = 0) }
        private val ERROR_DIALOGS =
            setOf("com.android.server.am.AppErrorDialog", "com.android.server.am.AppNotRespondingDialog")
        /** Stands for the window of an app that Android left out of the list. */
        private const val UNLISTED = -1
        /** Puts an app that is not listed below every window that is. */
        private const val BELOW_ALL = 1_000_000
        private const val MAX_CLOSE_TRIES = 3
    }
}

/** The top of a window's content, without the rest of it that Android would otherwise send along. */
private fun AccessibilityWindowInfo.rootOnly(): AccessibilityNodeInfo? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) getRoot(0) else root
