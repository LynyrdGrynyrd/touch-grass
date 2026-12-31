package com.andebugulin.nfcguard

/** A rectangle in screen pixels. Right and bottom are exclusive. */
data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val size: Long
        get() = if (right <= left || bottom <= top) 0L else (right - left).toLong() * (bottom - top)

    fun contains(other: Box): Boolean =
        left <= other.left && top <= other.top && right >= other.right && bottom >= other.bottom

    /** What stays in view when [other] lies on top. */
    operator fun minus(other: Box): List<Box> {
        val l = maxOf(left, other.left)
        val t = maxOf(top, other.top)
        val r = minOf(right, other.right)
        val b = minOf(bottom, other.bottom)
        if (l >= r || t >= b) return listOf(this)
        return listOf(
            Box(left, top, right, t), Box(left, t, l, b), Box(r, t, right, b), Box(left, b, right, bottom)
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
        /** Accessibility overlays, including our own covers. */
        OWN
    }

    companion object {
        const val MAIN_DISPLAY = 0
    }
}

/** A browser window showing a site that belongs to the blocked [app]. Its address [bar] stays usable. */
data class BlockedSite(val app: String, val host: String, val bar: Box)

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
        /** HOME is on its way, so this fills the screen until the app has gone. */
        val leaving: Boolean = false,
        val host: String? = null
    )

    data class Home(val window: Int, val app: String)
}

/** Turns the windows in view into what to cover, what to close and whether to go Home. */
object WindowPlanner {

    /** An app counts as sharing the screen while at least this fraction of its window is in view. */
    private const val SHARED_FRACTION = 8

    /**
     * @param launchers home screens. They are never covered on their own and never keep us from going Home.
     * @param essential other apps this phone relies on, such as the phone app and the keyboard.
     * @param screens the full size of each display.
     * @param visiting the app of a gentle visit.
     * @param locked the lock screen is up. Only apps the user picked by name are covered there, so an
     *   allow list never hides an alarm, the camera or an incoming call.
     * @param canGoHome false once HOME has proved unable to remove the app.
     * @param sites browser windows showing a blocked site, by window ID.
     */
    fun plan(
        windows: List<ScreenWindow>,
        rule: BlockDecider.Rule,
        launchers: Set<String> = emptySet(),
        essential: Set<String> = emptySet(),
        screens: Map<Int, Box> = emptyMap(),
        visiting: String? = null,
        locked: Boolean = false,
        canGoHome: Boolean = true,
        sites: Map<Int, BlockedSite> = emptyMap()
    ): WindowPlan {
        if (locked && rule.blockMode == BlockMode.ALLOW_SELECTED) return WindowPlan()
        val exempt = launchers + essential
        fun blocked(window: ScreenWindow): Boolean {
            val app = window.app ?: return false
            if (app == visiting || !BlockDecider.blocks(rule, app, exempt)) return false
            return when (window.kind) {
                ScreenWindow.Kind.APP -> true
                // An allow list cannot tell a chat bubble from a part of the phone's own interface.
                ScreenWindow.Kind.SYSTEM -> rule.blockMode == BlockMode.BLOCK_SELECTED
                ScreenWindow.Kind.KEYBOARD, ScreenWindow.Kind.OWN -> false
            }
        }

        val covers = mutableListOf<WindowPlan.Cover>()
        val dismiss = mutableListOf<Int>()
        val seen = mutableListOf<Pair<ScreenWindow, String>>()
        var home: WindowPlan.Home? = null

        for ((display, unordered) in windows.groupBy { it.display }) {
            val stack = unordered.sortedBy { it.layer }
            val exact = mutableListOf<WindowPlan.Cover>()
            val covered = mutableListOf<Box>()
            val leavable = mutableListOf<ScreenWindow>()

            for (window in stack) {
                val isBlocked = blocked(window)
                val site = if (isBlocked) null else sites[window.id]?.takeIf { it.app != visiting }
                if (!isBlocked && site == null) continue
                val inTheWay = stack.filter { it.layer > window.layer && it.kind != ScreenWindow.Kind.OWN && !blocked(it) }
                val visible = inTheWay.fold(window.area) { left, above -> left.uncoveredBy(above) }
                if (visible.isEmpty()) continue

                val app = site?.app ?: requireNotNull(window.app)
                seen += window to app
                if (isBlocked && window.pip) dismiss += window.id
                if (isBlocked && !window.pip && window.kind == ScreenWindow.Kind.APP) leavable += window

                val area = (listOfNotNull(site?.bar) + covered).fold(visible) { left, box -> left - box }
                if (area.isEmpty()) continue
                covered += area
                exact += WindowPlan.Cover(window.id, app, display, area, host = site?.host)
            }

            val top = leavable.maxByOrNull { it.layer }
            val screen = screens[display]
            val shared = stack.any { it.kind == ScreenWindow.Kind.APP && !it.pip && it.app !in launchers &&
                !blocked(it) && it.isInView(stack) }
            if (canGoHome && !locked && display == ScreenWindow.MAIN_DISPLAY && top != null && screen != null && !shared) {
                home = WindowPlan.Home(top.id, requireNotNull(top.app))
                val stays = stack.filter { it.layer > top.layer && it.app !in launchers &&
                    it.kind != ScreenWindow.Kind.OWN && !blocked(it) }
                val area = stays.fold(listOf(screen)) { left, above -> left.uncoveredBy(above) }
                covers += WindowPlan.Cover(top.id, home.app, display, area, leaving = true)
            } else covers += exact
        }

        val inUseFirst = seen.sortedWith(compareByDescending<Pair<ScreenWindow, String>> { it.first.focused }
            .thenByDescending { it.first.layer })
        return WindowPlan(covers, home, dismiss, inUseFirst.map { it.second }.distinct())
    }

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
    private fun ScreenWindow.isInView(stack: List<ScreenWindow>): Boolean {
        val above = stack.filter { it.layer > layer && it.kind == ScreenWindow.Kind.APP && !it.pip }.flatMap { it.area }
        val left = above.fold(area) { boxes, box -> boxes - box }
        return left.sumOf { it.size } * SHARED_FRACTION >= area.sumOf { it.size } && left.isNotEmpty()
    }
}
