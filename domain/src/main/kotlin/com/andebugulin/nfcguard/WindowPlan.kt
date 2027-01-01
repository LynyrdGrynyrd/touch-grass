package com.andebugulin.nfcguard

import kotlin.math.abs
import kotlin.math.roundToInt

/** A rectangle in screen pixels. Right and bottom are exclusive. */
data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val size: Long
        get() = if (right <= left || bottom <= top) 0L else (right - left).toLong() * (bottom - top)

    /** The part that belongs to both. Its [size] is 0 when they don't overlap. */
    infix fun and(other: Box) =
        Box(maxOf(left, other.left), maxOf(top, other.top), minOf(right, other.right), minOf(bottom, other.bottom))

    /** What stays in view when [other] lies on top. */
    operator fun minus(other: Box): List<Box> {
        val both = this and other
        if (both.size == 0L) return listOf(this)
        return listOf(
            Box(left, top, right, both.top), Box(left, both.top, both.left, both.bottom),
            Box(both.right, both.top, right, both.bottom), Box(left, both.bottom, right, bottom)
        ).filter { it.size > 0L }
    }
}

/** One window as Android lists it. A higher [layer] is nearer the user. */
data class ScreenWindow(
    val id: Int,
    /** Null until Android tells us whose window this is. */
    val app: String?,
    val area: List<Box>,
    val layer: Int,
    val kind: Kind = Kind.APP,
    val pip: Boolean = false,
    val focused: Boolean = false,
    val display: Int = MAIN_DISPLAY
) {
    enum class Kind {
        APP, KEYBOARD,
        /** Status bar, notification shade, and anything an app floats over other apps. */
        SYSTEM,
        /** The bar between the two halves of a split screen. */
        DIVIDER,
        /** Accessibility overlays, including our own covers. */
        OWN
    }

    companion object {
        const val MAIN_DISPLAY = 0
    }
}

/**
 * Where an address bar is, measured in its own window of [width] by [height]. From Android 13 on, a window is listed
 * smaller than it is while it opens, and everything in it is smaller too.
 */
data class AddressStrip(val top: Int, val bottom: Int, val width: Int, val height: Int) {
    /** The full width of this [window]. After a turn or a new size, the bar keeps its height and its edge. */
    fun on(window: Box): Box {
        val high = window.bottom - window.top
        val shrunk = (window.right - window.left).toDouble() / width
        val scale = if (abs(high - height * shrunk) <= height / 50.0) shrunk else 1.0
        val from = window.top + if (top + bottom > height) high - height * scale else 0.0
        return Box(window.left, (from + top * scale).roundToInt(), window.right, (from + bottom * scale).roundToInt())
    }
}

/**
 * A browser window showing a site that belongs to the blocked [app].
 *
 * @param bar stays usable as the way to another address, unless there is [newTabIn].
 * @param newTabIn the browser, if its cover can open a new tab. Otherwise an address that never loads would uncover the
 *   page for good: the bar names it at once, and nothing in the bar tells that the old page is still up.
 */
data class BlockedSite(val app: String, val host: String, val bar: AddressStrip, val newTabIn: String? = null)

data class WindowPlan(
    val covers: List<Cover> = emptyList(),
    val home: Home? = null,
    /** Picture-in-picture windows to close. */
    val dismiss: List<Int> = emptyList(),
    /** Every blocked app in view, the one in use first. */
    val blocked: List<String> = emptyList()
) {
    data class Cover(
        val window: Int,
        val app: String,
        val display: Int,
        val area: List<Box>,
        /** Hidden too, but touches here move the split-screen divider and never reach the app. */
        val underDivider: List<Box> = emptyList(),
        /** HOME is on its way, so this fills the screen until the app has gone. */
        val leaving: Boolean = false,
        val host: String? = null,
        val newTabIn: String? = null,
        val pip: Boolean = false
    )

    /** @param showsThrough other apps float windows over so much of it that its cover hides too little. */
    data class Home(val window: Int, val app: String, val showsThrough: Boolean = false)
}

/** Turns the windows in view into what to cover, what to close and whether to go Home. */
object WindowPlanner {

    /** An app counts as sharing the screen while at least this fraction of its window is in view. */
    private const val SHARED_FRACTION = 8

    /** A cover that leaves at least this fraction of the app open below other apps' floating windows is not enough. */
    const val OPEN_FRACTION = 4

    /**
     * @param screen the full size of the main display.
     * @param launchers home screens. They are never covered on their own and never keep us from going Home.
     * @param essential other apps this phone relies on, such as the phone app and the keyboard.
     * @param dialers phone apps besides [BlockDecider.CALL_APPS].
     * @param chosen apps the person installed. Only these have floating windows an allow list can block.
     * @param visiting the app of a gentle visit.
     * @param locked the lock screen is up. Only apps the user picked by name are covered there, so an
     *   allow list never hides an alarm, the camera or an incoming call.
     * @param stuck windows HOME has proved unable to remove. They stay covered where they are.
     * @param sites browser windows showing a blocked site, by window ID.
     * @param left windows that are listed but no longer on the screen. See [outOfFocus].
     * @param animated Android lists a window where its animation has it right now, and not where it will rest.
     */
    fun plan(
        windows: List<ScreenWindow>,
        rule: BlockDecider.Rule,
        screen: Box,
        launchers: Set<String> = emptySet(),
        essential: Set<String> = emptySet(),
        dialers: Set<String> = emptySet(),
        chosen: Set<String> = emptySet(),
        visiting: String? = null,
        locked: Boolean = false,
        stuck: Set<Int> = emptySet(),
        sites: Map<Int, BlockedSite> = emptyMap(),
        left: Set<Int> = emptySet(),
        animated: Boolean = false
    ): WindowPlan {
        if (locked && rule.blockMode == BlockMode.ALLOW_SELECTED) return WindowPlan()
        val exempt = launchers + essential
        /** Nobody can drag a covered window off the keypad or the answer button. */
        fun liesOverAPhoneApp(window: ScreenWindow) = windows.any { below ->
            (below.app in BlockDecider.CALL_APPS || below.app in dialers) &&
                below.display == window.display && below.layer < window.layer &&
                below.area.any { a -> window.area.any { (a and it).size > 0L } }
        }
        fun blocked(window: ScreenWindow): Boolean {
            val app = window.app ?: return false
            if (app == visiting || !BlockDecider.blocks(rule, app, exempt)) return false
            return when (window.kind) {
                ScreenWindow.Kind.APP -> true
                // An allow list does not name the phone's own floating controls, so leave those alone.
                ScreenWindow.Kind.SYSTEM ->
                    (rule.blockMode == BlockMode.BLOCK_SELECTED || app in chosen) && !liesOverAPhoneApp(window)
                ScreenWindow.Kind.KEYBOARD, ScreenWindow.Kind.DIVIDER, ScreenWindow.Kind.OWN -> false
            }
        }

        val onScreen = windows.filterNot { it.id in left && (blocked(it) || it.id in sites) }
        val covers = mutableListOf<WindowPlan.Cover>()
        val dismiss = mutableListOf<Int>()
        val seen = mutableListOf<Pair<ScreenWindow, String>>()
        var home: WindowPlan.Home? = null

        for ((display, unordered) in onScreen.groupBy { it.display }) {
            val stack = unordered.sortedBy { it.layer }
            val exact = mutableListOf<WindowPlan.Cover>()
            val covered = mutableListOf<Box>()
            val leavable = mutableMapOf<ScreenWindow, List<Box>>()

            for (window in stack) {
                val isBlocked = blocked(window)
                val site = if (isBlocked) null else sites[window.id]?.takeIf { it.app != visiting }
                if (!isBlocked && site == null) continue
                val (dividers, inTheWay) = stack
                    .filter { it.layer > window.layer && it.kind != ScreenWindow.Kind.OWN && !blocked(it) }
                    .partition { it.kind == ScreenWindow.Kind.DIVIDER }
                val (floated, hiding) = inTheWay.partition { it.isFloatedByApp(exempt) }
                val place = when {
                    animated -> window.atRest(stack, screen)
                    site != null && window.isOpening(site.bar, stack, screen) -> listOf(screen)
                    else -> window.area
                }
                val behindFloated = hiding.fold(place) { left, above -> left.uncoveredBy(above) }
                if (behindFloated.isEmpty()) continue
                val visible = floated.fold(behindFloated) { left, above -> left.uncoveredBy(above) }

                val app = site?.app ?: requireNotNull(window.app)
                seen += window to app
                if (window.pip) dismiss += window.id
                if (isBlocked && !window.pip && window.kind == ScreenWindow.Kind.APP && window.id !in stuck) {
                    leavable[window] = behindFloated
                }

                // A picture-in-picture window has no address bar, only a place where it used to be.
                val bar = site?.bar?.takeUnless { window.pip || site.newTabIn != null }?.on(place.reduce { all, part ->
                    Box(minOf(all.left, part.left), minOf(all.top, part.top), maxOf(all.right, part.right), maxOf(all.bottom, part.bottom))
                })
                val area = (listOfNotNull(bar) + covered).fold(visible) { left, box -> left - box }
                if (area.isEmpty()) continue
                covered += area
                val divider = dividers.flatMap { it.area }
                exact += WindowPlan.Cover(window.id, app, display,
                    area = divider.fold(area) { left, box -> left - box },
                    underDivider = area.flatMap { part -> divider.map { part and it } }.filter { it.size > 0L },
                    host = site?.host, newTabIn = site?.newTabIn, pip = window.pip)
            }

            val top = leavable.keys.maxByOrNull { it.layer }
            val shared = stack.any { it.kind == ScreenWindow.Kind.APP && !it.pip && it.app !in launchers &&
                !blocked(it) && it.isInView(stack) }
            // Home does not end a split screen before Android 12. While one is being set up, the other half
            // is Recents or the home screen, and the app about to open there may be allowed.
            val split = stack.any { it.kind == ScreenWindow.Kind.DIVIDER }
            val homes = stack.filter { it.app in launchers && it.isInView(stack) }
            val atHome = homes.any { it.focused }
            if (!locked && display == ScreenWindow.MAIN_DISPLAY && top != null && !shared && !split && !atHome) {
                val stays = stack.filter { it.layer > top.layer && it.app !in launchers &&
                    it.kind != ScreenWindow.Kind.OWN && !blocked(it) }
                val area = stays.fold(listOf(screen)) { left, above -> left.uncoveredBy(above) }
                val inView = leavable.getValue(top)
                val open = area.fold(inView) { left, box -> left - box }.sumOf { (it and screen).size }
                home = WindowPlan.Home(top.id, requireNotNull(top.app),
                    showsThrough = open > 0L && open * OPEN_FRACTION >= inView.sumOf { it.size })
                // A pop-up in use leaves the home screen around it free. An app that opens from there has no focus
                // yet, or Android no longer lists the home screen.
                covers += if (top.focused && homes.isNotEmpty()) exact
                    else listOf(WindowPlan.Cover(top.id, home.app, display, area, leaving = true))
            } else covers += exact
        }

        val inUseFirst = seen.sortedWith(compareByDescending<Pair<ScreenWindow, String>> { it.first.focused }
            .thenByDescending { it.first.layer })
        return WindowPlan(covers, home, dismiss, inUseFirst.map { it.second }.distinct())
    }

    /** The notification shade, the power menu or the like fills the main display, so no cover may lie there. */
    fun isHidden(windows: List<ScreenWindow>, screen: Box, exempt: Set<String>): Boolean =
        isFilled(windows.filterNot { it.isFloatedByApp(exempt) }, screen)

    /** Like [isHidden], but by what apps float over others too. That may let an app show through. */
    fun isFilled(windows: List<ScreenWindow>, screen: Box): Boolean = windows
        .filter { it.kind == ScreenWindow.Kind.SYSTEM && it.display == ScreenWindow.MAIN_DISPLAY }
        .fold(listOf(screen)) { left, above -> left.uncoveredBy(above) }.isEmpty()

    /**
     * An app with permission to draw over others can fill the screen and still show what is below. We can't
     * tell, and it can be an alarm. So it never hides an app from us, and it is never covered to hide one.
     */
    private fun ScreenWindow.isFloatedByApp(exempt: Set<String>) = kind == ScreenWindow.Kind.SYSTEM &&
        app != null && app !in BlockDecider.CRITICAL_SYSTEM_APPS && app !in exempt

    /**
     * Apps listed over the one that has the focus, hiding all of it. Android gives the focus to what is in
     * front, so they are on their way in or out. One that stays like this is not on the screen at all.
     *
     * @param before what this returned last time. It still holds while nothing has the focus.
     */
    fun outOfFocus(windows: List<ScreenWindow>, before: Set<Int>): Set<Int> {
        val apps = windows.filter { it.kind == ScreenWindow.Kind.APP }
        return apps.filter { window ->
            val inUse = apps.find { it.focused && it.display == window.display }
            when {
                window.focused || window.pip -> false
                inUse == null -> window.id in before
                inUse.layer > window.layer -> false
                else -> {
                    // Older apps stop at the system bars, where the home screen goes on.
                    val betweenBars = windows
                        .filter { it.kind == ScreenWindow.Kind.SYSTEM && it.display == window.display && it.layer > inUse.layer }
                        .fold(inUse.area) { left, bar -> left.uncoveredBy(bar) }
                    window.area.fold(betweenBars) { left, box -> left - box }.isEmpty()
                }
            }
        }.mapTo(HashSet()) { it.id }
    }

    /**
     * Where an app that slides in will rest. It comes from below the screen, and a cover that followed it would
     * always arrive late. In split screen the top or left half has a higher layer than the other one. If that
     * one is not listed, this stays where Android lists it. A cover on the wrong half would leave the app open.
     * Pop-ups and what the magnifier enlarges can stay past the edge, and both have another size.
     */
    private fun ScreenWindow.atRest(stack: List<ScreenWindow>, screen: Box): List<Box> {
        val divider = stack.find { it.kind == ScreenWindow.Kind.DIVIDER }?.area?.single()
        val wholeOrHalf = stack.filter { it.kind == ScreenWindow.Kind.APP && it.area.single().let { box ->
            box.right - box.left == screen.right || box.bottom - box.top == screen.bottom
        } }
        val box = area.single()
        if (!focused || this !in wholeOrHalf || box.bottom == screen.bottom) return area
        val up = when {
            divider == null || wholeOrHalf.any { it.layer > layer } -> maxOf(0, box.bottom - screen.bottom)
            box.bottom > divider.bottom &&
                wholeOrHalf.any { it.layer < layer && it.area.single().top >= divider.top } -> box.top
            else -> 0
        }
        return listOf(Box(box.left, box.top - up, box.right, box.bottom - up))
    }

    /**
     * A browser as large as the screen, in use and with no other app listed, is narrower only while it opens. A cover
     * that followed it would leave the page open at the sides.
     */
    private fun ScreenWindow.isOpening(bar: AddressStrip, stack: List<ScreenWindow>, screen: Box) =
        focused && !pip && display == ScreenWindow.MAIN_DISPLAY && bar.width == screen.right && bar.height == screen.bottom &&
            area.all { it.right - it.left < screen.right } &&
            stack.none { it.kind == ScreenWindow.Kind.APP && !it.pip && it.id != id }

    /**
     * Android leaves fully hidden windows out of its list. So when an unfocused system window seems to
     * hide everything, its bounds are too coarse: the menu over a picture-in-picture window and the
     * frame around an open bubble both let the app show through.
     */
    private fun List<Box>.uncoveredBy(above: ScreenWindow): List<Box> {
        val left = above.area.fold(this) { boxes, box -> boxes - box }
        return if (left.isEmpty() && above.kind == ScreenWindow.Kind.SYSTEM && !above.focused) this else left
    }

    private operator fun List<Box>.minus(box: Box): List<Box> = flatMap { it - box }

    /** While one app opens over another, the old one is still listed with only an edge showing. */
    fun ScreenWindow.isInView(stack: List<ScreenWindow>): Boolean {
        val above = stack.filter { it.layer > layer && it.kind == ScreenWindow.Kind.APP && !it.pip }.flatMap { it.area }
        val left = above.fold(area) { boxes, box -> boxes - box }
        return left.sumOf { it.size } * SHARED_FRACTION >= area.sumOf { it.size } && left.isNotEmpty()
    }
}
