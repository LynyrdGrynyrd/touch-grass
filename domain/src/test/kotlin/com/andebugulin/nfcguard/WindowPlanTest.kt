package com.andebugulin.nfcguard

import com.andebugulin.nfcguard.ScreenWindow.Kind
import com.andebugulin.nfcguard.WindowPlan.Cover
import com.andebugulin.nfcguard.WindowPlan.Home
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowPlanTest {

    private val screen = Box(0, 0, 1000, 2000)
    private val top = Box(0, 0, 1000, 990)
    private val bottom = Box(0, 1010, 1000, 2000)
    private val statusBar = window(90, "com.android.systemui", Box(0, 0, 1000, 80), 90, Kind.SYSTEM)
    private val navigation = window(91, "com.android.systemui", Box(0, 1950, 1000, 2000), 91, Kind.SYSTEM)

    private val divider = window(3, null, Box(0, 990, 1000, 1010), 5, Kind.DIVIDER)

    private val blockList = BlockDecider.Rule(BlockMode.BLOCK_SELECTED, setOf("social", "video"))
    private val allowList = BlockDecider.Rule(BlockMode.ALLOW_SELECTED, setOf("notes", "maps"))

    private fun window(
        id: Int, app: String?, bounds: Box, layer: Int, kind: Kind = Kind.APP,
        pip: Boolean = false, focused: Boolean = false, display: Int = 0
    ) = ScreenWindow(id, app, listOf(bounds), layer, kind, pip, focused, display)

    private fun plan(
        vararg windows: ScreenWindow,
        rule: BlockDecider.Rule = blockList,
        essential: Set<String> = emptySet(),
        dialers: Set<String> = emptySet(),
        chosen: Set<String> = emptySet(),
        visiting: String? = null,
        locked: Boolean = false,
        stuck: Set<Int> = emptySet(),
        sites: Map<Int, BlockedSite> = emptyMap(),
        animated: Boolean = false
    ) = WindowPlanner.plan(windows.toList(), rule, screen, setOf("home"), essential, dialers, chosen,
        visiting, locked, stuck, sites, animated = animated)

    private fun WindowPlan.covers(x: Int, y: Int, display: Int = 0) = covers.any { cover ->
        cover.display == display && cover.area.any { x >= it.left && x < it.right && y >= it.top && y < it.bottom }
    }

    private fun assertUntouched(plan: WindowPlan) = assertEquals(WindowPlan(), plan)

    // One app on the screen

    @Test fun `an empty screen needs nothing`() = assertUntouched(plan())

    @Test fun `an allowed app is left alone`() =
        assertUntouched(plan(window(1, "notes", screen, 1), statusBar, navigation))

    @Test fun `a blocked app is covered between the system bars and sent Home`() {
        val plan = plan(window(1, "social", screen, 1, focused = true), statusBar, navigation)
        assertEquals(listOf(Cover(1, "social", 0, listOf(Box(0, 80, 1000, 1950)), leaving = true)), plan.covers)
        assertEquals(Home(1, "social"), plan.home)
        assertEquals(listOf("social"), plan.blocked)
        assertTrue(plan.dismiss.isEmpty())
    }

    @Test fun `an allow list blocks everything it does not name`() {
        assertEquals("social", plan(window(1, "social", screen, 1), rule = allowList).home?.app)
        assertUntouched(plan(window(1, "maps", screen, 1), rule = allowList))
    }

    @Test fun `a window without a known app is never blocked`() {
        assertUntouched(plan(window(1, null, screen, 1), rule = allowList))
        assertUntouched(plan(window(1, null, screen, 1)))
    }

    @Test fun `home screens and essential apps survive an empty allow list`() {
        val nothing = BlockDecider.Rule(BlockMode.ALLOW_SELECTED, emptySet())
        assertUntouched(plan(window(1, "home", screen, 1), rule = nothing))
        assertUntouched(plan(window(1, "my.dialer", screen, 1), rule = nothing, essential = setOf("my.dialer")))
        for (app in listOf("com.android.settings", "com.android.server.telecom", "com.samsung.android.incallui",
            "com.android.phone", "org.touchgrass.nfcguard", "com.google.android.permissioncontroller")) {
            assertUntouched(plan(window(1, app, screen, 1), rule = nothing))
        }
    }

    @Test fun `a call screen over a blocked app stays usable`() {
        val plan = plan(
            window(1, "social", screen, 1), window(2, "my.dialer", top, 2),
            rule = allowList, essential = setOf("my.dialer")
        )
        assertNull(plan.home)
        assertFalse(plan.covers(500, 500))
        assertTrue(plan.covers(500, 1500))
    }

    // Opening and closing

    @Test fun `an app growing out of its icon already has the whole screen covered`() {
        val plan = plan(window(1, "home", screen, 1), window(2, "social", Box(400, 900, 600, 1100), 2), statusBar)
        assertEquals("social", plan.home?.app)
        assertTrue(plan.covers(10, 1990))
        assertFalse(plan.covers(10, 10))
    }

    @Test fun `the sliver of an app being replaced does not keep the blocked one open`() {
        val plan = plan(window(1, "notes", screen, 1), window(2, "social", Box(0, 60, 1000, 2000), 2))
        assertEquals("social", plan.home?.app)
    }

    @Test fun `once Home has failed only the app itself is covered`() {
        val popup = Box(100, 300, 700, 1200)
        val plan = plan(window(1, "home", screen, 1), window(2, "social", popup, 2), stuck = setOf(2))
        assertNull(plan.home)
        assertEquals(listOf(Cover(2, "social", 0, listOf(popup))), plan.covers)
        assertFalse(plan.covers(50, 50))
        val next = plan(window(1, "video", screen, 1), window(2, "social", popup, 2), stuck = setOf(2))
        assertEquals(Home(1, "video"), next.home)
    }

    // Sharing the screen

    @Test fun `split screen covers the blocked half only`() {
        val plan = plan(window(1, "social", top, 1), window(2, "notes", bottom, 2, focused = true), divider, statusBar)
        assertNull(plan.home)
        assertEquals(listOf(Cover(1, "social", 0, listOf(Box(0, 80, 1000, 990)))), plan.covers)
        assertFalse(plan.covers(500, 1000))
    }

    private fun Box.lower(by: Int) = Box(left, top + by, right, bottom + by)

    @Test fun `an app that slides into the bottom half is covered where it will rest`() {
        val other = window(2, "notes", top, 4)
        fun cover(by: Int, app: String = "social", focused: Boolean = true, animated: Boolean = true) =
            plan(window(1, app, bottom.lower(by), 1, focused = focused), other, divider, navigation, animated = animated)
        val rest = cover(0)
        assertEquals(listOf(Box(0, 1010, 1000, 1950)), rest.covers.single().area)
        for (by in listOf(1_100, 400, 30)) assertEquals(rest, cover(by))

        val listed = listOf(Box(0, 1410, 1000, 1950), Box(0, 2000, 1000, 2400))
        assertEquals("on its way out", listed, cover(400, focused = false).covers.single().area)
        assertEquals("where Android lists where it will rest", listed, cover(400, animated = false).covers.single().area)
        assertUntouched(cover(400, app = "maps"))
    }

    @Test fun `an app that slides into the top half never has its cover over the other one`() {
        fun plan(by: Int) = plan(window(1, "social", top.lower(by), 4, focused = true),
            window(2, "notes", bottom, 1), divider, statusBar, animated = true)
        val rest = plan(0)
        assertEquals(listOf(Box(0, 80, 1000, 990)), rest.covers.single().area)
        for (by in listOf(1_050, 400, 30)) assertEquals(rest, plan(by))

        val older = Box(0, 60, 1000, 990)
        assertEquals("one that stops at the status bar is at rest", listOf(older),
            plan(window(1, "social", older, 4, focused = true), window(2, "notes", bottom, 1), divider, animated = true)
                .covers.single().area)
    }

    @Test fun `a blocked half keeps its cover when Android leaves the other half out`() {
        val rest = listOf(Box(0, 1010, 1000, 1950))
        fun area(by: Int, vararg others: ScreenWindow) =
            plan(window(1, "social", bottom.lower(by), 3, focused = true), divider, navigation, *others, animated = true)
                .covers.single().area
        val home = window(4, "home", screen, 1)
        assertEquals(rest, area(0))
        assertEquals(rest, area(0, home))
        assertEquals("the app it replaced is still listed", rest, area(0, window(4, "maps", bottom, 1)))
        val listed = listOf(Box(0, 1110, 1000, 1950), Box(0, 2000, 1000, 2100))
        assertEquals("nothing says which half it slides into", listed, area(100))
        assertEquals("nor does the home screen behind it", listed, area(100, home))
    }

    @Test fun `the halves of a screen on its side are covered where they will rest too`() {
        val left = Box(0, 0, 990, 1000)
        val right = Box(1010, 0, 2000, 1000)
        val divider = window(3, null, Box(990, 0, 1010, 1000), 5, Kind.DIVIDER)
        fun area(half: Box, layer: Int, other: ScreenWindow) = WindowPlanner.plan(
            listOf(window(1, "social", half.lower(700), layer, focused = true), other, divider),
            blockList, Box(0, 0, 2000, 1000), animated = true).covers.single().area
        assertEquals(listOf(left), area(left, 4, window(2, "notes", right, 1)))
        assertEquals(listOf(right), area(right, 1, window(2, "notes", left, 4)))
    }

    @Test fun `an app that slides in over the whole screen is covered where it will rest`() {
        val plan = plan(window(1, "social", screen.lower(900), 1, focused = true), statusBar, animated = true)
        assertEquals(listOf(Box(0, 80, 1000, 2000)), plan.covers.single().area)
    }

    @Test fun `a browser that slides in with a blocked site keeps its address bar free`() {
        val site = BlockedSite("video", "video.example", AddressStrip(0, 100, 1000, 990))
        val plan = plan(window(1, "browser", bottom.lower(400), 1, focused = true), window(2, "notes", top, 4), divider,
            sites = mapOf(1 to site), animated = true)
        assertEquals(listOf(Box(0, 1110, 1000, 2000)), plan.covers.single().area)
    }

    @Test fun `a pop-up over a split screen is covered where it is`() {
        val popUp = Box(300, 1500, 700, 2200)
        val plan = plan(window(1, "social", popUp, 4, focused = true), window(2, "notes", bottom, 1),
            window(5, "maps", top, 2), divider, animated = true)
        assertEquals(listOf(popUp), plan.covers.single().area)
    }

    @Test fun `a half that the magnifier enlarges is covered where it is`() {
        // Android 8 lists windows enlarged then. This is the upper part of the screen at twice its size.
        val enlarged = Box(0, 2020, 2000, 4000)
        val plan = plan(window(1, "social", enlarged, 1, focused = true),
            window(2, "notes", Box(0, 0, 2000, 1980), 4), divider, animated = true)
        assertEquals(listOf(enlarged), plan.covers.single().area)
    }

    @Test fun `a blocked half stays covered until the app that replaces it has arrived`() {
        val plan = plan(window(1, "social", bottom, 1), window(4, "maps", bottom.lower(500), 2, focused = true),
            window(2, "notes", top, 4), divider, animated = true)
        assertEquals(listOf(Box(0, 1010, 1000, 1510)), plan.covers.single().area)
    }

    @Test fun `split screen with two blocked apps covers both and leaves the divider free`() {
        val plan = plan(window(1, "social", top, 1), window(2, "video", bottom, 2, focused = true),
            divider, statusBar, navigation)
        assertNull(plan.home)
        assertEquals(listOf("video", "social"), plan.blocked)
        assertTrue(plan.covers(500, 500) && plan.covers(500, 1500))
        assertFalse("the divider ends split screen", plan.covers(500, 1000))
        assertFalse("so does Home", plan.covers(500, 1970))
    }

    @Test fun `only an app that hides the one in use is out of focus`() {
        val home = window(1, "home", screen, 1, focused = true)
        fun outOfFocus(vararg windows: ScreenWindow, before: Set<Int> = emptySet()) =
            WindowPlanner.outOfFocus(windows.toList(), before)
        val full = window(2, "social", screen, 2)
        assertEquals(setOf(2), outOfFocus(home, full, statusBar))
        assertEquals("the system bars are not the app's", setOf(2),
            outOfFocus(home, window(2, "social", Box(0, 80, 1000, 1950), 2), statusBar, navigation))
        assertEquals("a pop-up leaves the home screen in view", emptySet<Int>(),
            outOfFocus(home, window(2, "social", Box(20, 100, 980, 1930), 2), statusBar, navigation))
        assertEquals("split screen", emptySet<Int>(),
            outOfFocus(window(1, "notes", top, 1, focused = true), window(2, "social", bottom, 2), divider))
        assertEquals("behind the app in use", emptySet<Int>(), outOfFocus(home.copy(layer = 3), full))
        assertEquals("in use itself", emptySet<Int>(), outOfFocus(home.copy(focused = false), full.copy(focused = true)))

        // Nothing has the focus for a moment while an app opens.
        assertEquals(emptySet<Int>(), outOfFocus(home.copy(focused = false), full))
        assertEquals(setOf(2), outOfFocus(home.copy(focused = false), full, before = setOf(2)))
    }

    @Test fun `a pop-up over the home screen in use is covered where it is`() {
        val popup = Box(100, 300, 900, 1500)
        val home = window(1, "home", screen, 1, focused = true)
        val plan = plan(home, window(2, "social", popup, 2), statusBar)
        assertNull("the person is already there", plan.home)
        assertEquals(listOf(Cover(2, "social", 0, listOf(popup))), plan.covers)
        val inUse = plan(home.copy(focused = false), window(2, "social", popup, 2, focused = true), statusBar)
        assertEquals("HOME still ends it", "social", inUse.home?.app)
        assertEquals("the home screen around it stays free", plan.covers, inUse.covers)
        val large = plan(home.copy(focused = false), window(2, "social", Box(20, 50, 980, 1950), 2, focused = true))
        assertEquals("only an edge of it can be seen", listOf(screen), large.covers.single().area)
        assertEquals("the home screen cannot be seen", "social", plan(home, window(2, "social", screen, 2)).home?.app)
    }

    @Test fun `a window that has left is neither covered nor sent Home`() {
        val windows = listOf(window(1, "notes", screen, 1, focused = true), window(2, "social", screen, 2))
        assertEquals("social", WindowPlanner.plan(windows, blockList, screen).home?.app)
        assertEquals(WindowPlan(), WindowPlanner.plan(windows, blockList, screen, left = setOf(2)))

        val site = mapOf(2 to BlockedSite("social", "social.example", bar))
        assertEquals("nor is a browser", WindowPlan(), WindowPlanner.plan(
            listOf(windows[0], window(2, "browser", screen, 2)), blockList, screen, sites = site, left = setOf(2)))
    }

    @Test fun `a window that has left does not hide the blocked app in use`() {
        val windows = listOf(window(1, "video", screen, 1, focused = true), window(2, "social", screen, 2))
        val plan = WindowPlanner.plan(windows, blockList, screen, left = setOf(2))
        assertEquals("video", plan.home?.app)
        assertTrue(plan.covers(500, 500))
        assertEquals(listOf("video"), plan.blocked)
    }

    /** Most of the divider's window is see-through: room for a finger on both sides of a thin bar. */
    @Test fun `the blocked half is hidden up to the visible divider and dragging still works`() {
        val wide = window(3, null, Box(0, 940, 1000, 1060), 5, Kind.DIVIDER)
        val plan = plan(window(1, "social", top, 1), window(2, "notes", bottom, 2), wide, statusBar)
        assertEquals(listOf(Cover(1, "social", 0, listOf(Box(0, 80, 1000, 940)),
            underDivider = listOf(Box(0, 940, 1000, 990)))), plan.covers)

        // Android 14 only counts the handle.
        val handle = window(3, null, Box(400, 940, 600, 1060), 5, Kind.DIVIDER)
        val cover = plan(window(1, "notes", top, 1), window(2, "social", bottom, 2), handle).covers.single()
        assertEquals(listOf(Box(400, 1010, 600, 1060)), cover.underDivider)
        assertEquals(bottom.size, (cover.area + cover.underDivider).sumOf { it.size })
    }

    /** The other half is Recents or the home screen until the person has picked an app for it. */
    @Test fun `a split screen that is still being set up is never sent Home`() {
        for (other in listOf("home", "com.android.systemui")) {
            val plan = plan(window(1, "social", top, 1, focused = true), window(2, other, bottom, 2), divider, statusBar)
            assertNull(other, plan.home)
            assertEquals(other, listOf(Cover(1, "social", 0, listOf(Box(0, 80, 1000, 990)))), plan.covers)
        }
    }

    @Test fun `once the divider is dragged away the blocked app that is left goes Home`() =
        assertEquals("social", plan(window(1, "social", screen, 1), statusBar, navigation).home?.app)

    /** Before Android 12, Home shrinks the upper app to a strip and keeps the divider. */
    @Test fun `after Home a shrunk upper half stays covered and the home screen is free`() {
        val strip = Box(0, 0, 1000, 200)
        val plan = plan(window(1, "social", strip, 1), window(2, "home", Box(0, 220, 1000, 2000), 2, focused = true),
            window(3, null, Box(0, 160, 1000, 260), 5, Kind.DIVIDER), statusBar)
        assertNull(plan.home)
        assertTrue(plan.covers(500, 100))
        assertFalse(plan.covers(500, 1000))
    }

    @Test fun `an app whose name is still unknown counts as sharing`() {
        val plan = plan(window(1, "social", top, 1), window(2, null, bottom, 2))
        assertNull(plan.home)
        assertTrue(plan.covers(500, 500))
        assertFalse(plan.covers(500, 1500))
    }

    @Test fun `a blocked pop-up over an allowed app is covered without hiding the app`() {
        val popup = Box(300, 300, 800, 900)
        val plan = plan(window(1, "notes", screen, 1), window(2, "social", popup, 2, focused = true))
        assertNull(plan.home)
        assertEquals(listOf(popup), plan.covers.single().area)
    }

    @Test fun `an allowed pop-up over a blocked app keeps its own area`() {
        val plan = plan(window(1, "social", screen, 1), window(2, "notes", Box(300, 300, 800, 900), 2))
        assertNull(plan.home)
        assertFalse(plan.covers(500, 500))
        for ((x, y) in listOf(500 to 100, 100 to 500, 900 to 500, 500 to 1500)) assertTrue("$x,$y", plan.covers(x, y))
    }

    @Test fun `overlapping blocked windows are covered once`() {
        val plan = plan(
            window(1, "notes", bottom, 1), window(2, "social", Box(0, 0, 600, 600), 2),
            window(3, "video", Box(300, 300, 900, 900), 3)
        )
        assertEquals(2, plan.covers.size)
        assertEquals(600L * 600 + 600L * 600 - 300L * 300, plan.covers.sumOf { cover -> cover.area.sumOf { it.size } })
    }

    @Test fun `a blocked window hidden by others needs no cover`() {
        assertUntouched(plan(window(1, "social", top, 1), window(2, "notes", screen, 2)))
    }

    // Things that float

    @Test fun `a blocked picture-in-picture window is covered and closed`() {
        val pip = Box(600, 1500, 960, 1700)
        val plan = plan(window(1, "notes", screen, 1, focused = true), window(2, "video", pip, 2, pip = true))
        assertEquals(listOf(2), plan.dismiss)
        assertEquals(listOf(Cover(2, "video", 0, listOf(pip), pip = true)), plan.covers)
        assertNull(plan.home)
    }

    @Test fun `picture-in-picture over the home screen does not go Home`() {
        val plan = plan(window(1, "home", screen, 1), window(2, "video", Box(600, 1500, 960, 1700), 2, pip = true))
        assertNull(plan.home)
        assertEquals(listOf(2), plan.dismiss)
        assertFalse(plan.covers(100, 100))
    }

    @Test fun `the menu over a picture-in-picture window does not protect it`() {
        val pip = Box(600, 1500, 960, 1700)
        val menu = window(3, "com.android.systemui", pip, 3, Kind.SYSTEM)
        assertEquals(listOf(pip), plan(window(2, "video", pip, 2, pip = true), menu).covers.single().area)
    }

    @Test fun `an allowed picture-in-picture window stays usable and does not keep a blocked app open`() {
        val pip = Box(600, 1500, 960, 1700)
        val plan = plan(window(1, "social", screen, 1), window(2, "maps", pip, 2, pip = true))
        assertEquals("social", plan.home?.app)
        assertTrue(plan.dismiss.isEmpty())
        assertFalse(plan.covers(700, 1600))
    }

    @Test fun `a chat head is covered only when its app is on a block list`() {
        val head = window(2, "social", Box(900, 500, 1000, 600), 5, Kind.SYSTEM)
        val plan = plan(window(1, "notes", screen, 1), head)
        assertEquals(listOf(Box(900, 500, 1000, 600)), plan.covers.single().area)
        assertNull(plan.home)
        assertUntouched(plan(window(1, "notes", screen, 1), head, rule = allowList))
    }

    @Test fun `an allow list covers the floating windows of installed apps and leaves the phone's own`() {
        val notes = window(1, "notes", screen, 1)
        val player = window(2, "video", Box(500, 500, 1000, 800), 5, Kind.SYSTEM)
        val alarm = window(3, "maker.clock", Box(0, 1000, 1000, 1300), 6, Kind.SYSTEM)
        val plan = plan(notes, player, alarm, statusBar, rule = allowList, chosen = setOf("video", "notes"))
        assertEquals(listOf(Cover(2, "video", 0, player.area)), plan.covers)
        assertEquals(listOf("video"), plan.blocked)
        assertNull(plan.home)
        val allowed = window(2, "maps", Box(500, 500, 1000, 800), 5, Kind.SYSTEM)
        assertUntouched(plan(notes, allowed, rule = allowList, chosen = setOf("maps")))
    }

    /** Nobody can drag a covered chat head off the keypad or the answer button. */
    @Test fun `a floating window over the phone app is left alone`() {
        val head = window(2, "social", Box(900, 500, 1000, 600), 5, Kind.SYSTEM)
        val call = window(1, "com.samsung.android.incallui", screen, 1)
        val keypad = window(1, "my.dialer", screen, 1)
        assertUntouched(plan(call, head))
        assertUntouched(plan(keypad, head, essential = setOf("my.dialer"), dialers = setOf("my.dialer")))
        assertUntouched(plan(call, head, rule = allowList, chosen = setOf("social")))

        val settings = window(1, "com.android.settings", screen, 1)
        assertEquals("only calls are worth that gap", listOf("social"), plan(settings, head).blocked)
        val split = plan(window(1, "com.android.dialer", bottom, 1), window(3, "notes", top, 2), head)
        assertEquals("it lies over the other half", listOf("social"), split.blocked)
    }

    @Test fun `an open bubble is blocked although the bubble frame lies over it`() {
        val frame = window(3, "com.android.systemui", screen, 5, Kind.SYSTEM)
        val plan = plan(window(2, "social", Box(50, 400, 950, 1800), 2, focused = true), frame)
        assertEquals("social", plan.home?.app)
        assertTrue(plan.covers(500, 1000))
    }

    @Test fun `an open notification shade hides the app and is not covered`() {
        val shade = window(3, "com.android.systemui", screen, 9, Kind.SYSTEM, focused = true)
        assertUntouched(plan(window(1, "social", screen, 1), shade))
    }

    /** It may show the app below it. It may also be an alarm or a caller, so it is never covered. */
    @Test fun `a window that an app floats over everything does not keep the app below it open`() {
        val floated = window(3, "clock", screen, 9, Kind.SYSTEM, focused = true)
        val plan = plan(window(1, "social", screen, 1), floated)
        assertEquals(Home(1, "social", showsThrough = true), plan.home)
        assertTrue(plan.covers.all { it.area.isEmpty() })
        assertEquals(listOf("social"), plan.blocked)
        for (caller in listOf(plan(window(1, "social", screen, 1), floated.copy(app = "caller"), dialers = setOf("caller"),
            essential = setOf("caller")), plan(window(1, "social", screen, 1), floated.copy(app = "com.android.incallui")))) {
            assertUntouched(caller)
        }
        assertUntouched(plan(window(1, "social", screen, 1), window(2, "notes", screen, 2), floated))
    }

    @Test fun `a cover is not enough once apps float windows over a quarter of the blocked app`() {
        fun showsThrough(vararg above: ScreenWindow, app: Box = screen) =
            requireNotNull(plan(window(1, "social", app, 1), *above).home).showsThrough
        fun floated(area: Box, app: String? = "player") = window(3, app, area, 9, Kind.SYSTEM)
        assertFalse(showsThrough(floated(Box(0, 0, 1000, 499))))
        assertTrue(showsThrough(floated(Box(0, 0, 1000, 500))))
        assertTrue("two of them", showsThrough(floated(Box(0, 0, 1000, 250)), floated(Box(0, 1000, 1000, 1250)).copy(id = 4)))
        assertFalse("a chat head", showsThrough(floated(Box(900, 500, 1000, 600))))
        assertTrue("all but the navigation bar", showsThrough(floated(Box(0, 0, 1000, 1900)), statusBar, navigation))
        for (own in listOf("com.android.systemui", null)) {
            assertFalse("a panel of the phone's own or without a name", showsThrough(floated(Box(0, 0, 1000, 1500), own)))
        }
        val popup = Box(600, 500, 1400, 1000)
        assertFalse("half of a pop-up is off the screen", showsThrough(app = popup))
        assertTrue("it is smaller than a quarter of the screen", showsThrough(floated(popup), app = popup))
    }

    @Test fun `only a system window that fills the screen hides every app`() {
        val shade = window(3, "com.android.systemui", screen, 9, Kind.SYSTEM, focused = true)
        fun hidden(vararg windows: ScreenWindow) = WindowPlanner.isHidden(windows.toList(), screen, setOf("home"))
        assertTrue(hidden(shade))
        assertTrue("we may not know its name yet", hidden(shade.copy(app = null), statusBar))
        assertFalse(hidden(statusBar, navigation))
        assertFalse(hidden(statusBar, window(4, "android", Box(100, 800, 900, 1200), 8, Kind.SYSTEM, focused = true)))
        assertFalse(hidden(shade.copy(app = "clock")))
        assertFalse(hidden(shade.copy(display = 1)))
    }

    @Test fun `the keyboard stays usable`() {
        val keyboard = window(3, null, Box(0, 1300, 1000, 2000), 8, Kind.KEYBOARD)
        val plan = plan(window(1, "notes", top, 1), window(2, "social", bottom, 2), keyboard)
        assertEquals(listOf(Box(0, 1010, 1000, 1300)), plan.covers.single().area)
        assertUntouched(plan(window(1, "notes", screen, 1), keyboard.copy(app = "social")))
    }

    @Test fun `our own covers never change the plan`() {
        val app = window(1, "social", top, 1)
        val other = window(2, "notes", bottom, 2)
        val cover = window(7, "org.touchgrass.nfcguard", top, 99, Kind.OWN)
        assertEquals(plan(app, other), plan(app, other, cover))
        assertUntouched(plan(cover))
    }

    // Lock screen, visits, other displays

    /** It can be a call in a blocked messenger, or an alarm that an allow list does not name. */
    @Test fun `nothing is covered over the lock screen, whatever kind of list it is`() {
        for (rule in listOf(blockList, allowList)) {
            assertUntouched(plan(window(1, "social", screen, 1, focused = true), rule = rule, locked = true))
            assertUntouched(plan(window(1, "social", top, 1, pip = true), rule = rule, locked = true))
            assertUntouched(plan(window(1, "browser", screen, 1, focused = true), rule = rule, locked = true,
                sites = mapOf(1 to BlockedSite("video", "video.example", AddressStrip(0, 100, 1000, 2000)))))
        }
    }

    @Test fun `a visit opens one app and leaves the other covered`() {
        assertUntouched(plan(window(1, "social", screen, 1), visiting = "social"))
        val split = plan(window(1, "social", top, 1), window(2, "video", bottom, 2), visiting = "social")
        assertNull(split.home)
        assertEquals("video", split.covers.single().app)
        assertFalse(split.covers(500, 500))
    }

    @Test fun `each display is judged by its own windows`() {
        val plan = plan(window(1, "notes", screen, 1), window(2, "social", screen, 1, display = 2))
        assertNull(plan.home)
        assertEquals(listOf(Cover(2, "social", 2, listOf(screen))), plan.covers)
        assertFalse(plan.covers(500, 500))
    }

    // Blocked sites

    /** As the browser itself has it, at the size of the screen. */
    private val bar = AddressStrip(80, 200, 1000, 2000)
    private val belowBar = Box(0, 200, 1000, 2000)

    private fun siteIn(box: Box, bar: AddressStrip = this.bar, vararg others: ScreenWindow, focused: Boolean = true) =
        plan(window(1, "browser", box, 2, focused = focused), *others,
            sites = mapOf(1 to BlockedSite("social", "social.example", bar))).covers.single().area

    @Test fun `a blocked site is covered below the address bar`() {
        val site = BlockedSite("social", "social.example", bar)
        val plan = plan(window(1, "browser", screen, 1), statusBar, sites = mapOf(1 to site))
        assertNull(plan.home)
        assertEquals(listOf("social"), plan.blocked)
        assertEquals("social.example", plan.covers.single().host)
        assertFalse(plan.covers(500, 150))
        assertTrue(plan.covers(500, 1000))
        assertUntouched(plan(window(1, "browser", screen, 1), sites = mapOf(1 to site), visiting = "social"))
    }

    @Test fun `where a new tab can be opened a blocked site is covered with its address bar`() {
        fun area(box: Box, bar: AddressStrip, vararg others: ScreenWindow) = plan(window(1, "browser", box, 2, focused = true), *others,
            sites = mapOf(1 to BlockedSite("social", "social.example", bar, newTabIn = "browser"))).covers.single()
            .also { assertEquals("browser", it.newTabIn) }.area
        val belowStatusBar = listOf(Box(0, 80, 1000, 2000))
        assertEquals(belowStatusBar, area(screen, bar, statusBar))
        assertEquals("a bar at the bottom", belowStatusBar, area(screen, AddressStrip(1800, 1950, 1000, 2000), statusBar))
        assertEquals("while it opens", belowStatusBar, area(Box(100, 300, 900, 1900), bar, statusBar))
        assertEquals("only its own half", listOf(bottom), area(bottom, AddressStrip(0, 120, 1000, 990), window(2, "notes", top, 1), divider))
    }

    @Test fun `a browser that is still growing is covered as it will be`() {
        val growing = Box(100, 300, 900, 1900)
        assertEquals(listOf(belowBar), siteIn(growing, bar, statusBar))
        assertEquals(listOf(belowBar), siteIn(screen, bar, statusBar))

        // Android 13 tells only its size at that moment, so the cover grows with it. The bar is right at every size.
        val atThatMoment = AddressStrip(64, 160, 800, 1600)
        assertEquals(listOf(Box(100, 300, 900, 364), Box(100, 460, 900, 1900)), siteIn(growing, atThatMoment))
        assertEquals(listOf(belowBar), siteIn(screen, atThatMoment, statusBar))
    }

    @Test fun `the address bar reaches across a browser that Android lists in parts`() {
        val parts = window(1, "browser", screen, 1).copy(area = listOf(Box(0, 0, 900, 100), Box(0, 100, 1000, 2000)))
        val plan = plan(parts, sites = mapOf(1 to BlockedSite("social", "social.example", bar)))
        assertEquals(listOf(Box(0, 0, 900, 80), belowBar), plan.covers.single().area)
    }

    @Test fun `a small browser that may stay small is covered where it is`() {
        val small = Box(100, 300, 900, 1900)
        val exact = listOf(Box(100, 300, 900, 364), Box(100, 460, 900, 1900))
        assertEquals("over the home screen", exact, siteIn(small, bar, window(2, "home", screen, 1)))
        assertEquals("over another app", exact, siteIn(small, bar, window(2, "notes", screen, 1)))
        assertEquals("on its way out", exact, siteIn(small, focused = false))
        val popUp = AddressStrip(0, 100, 800, 1600)
        assertEquals("a pop-up", listOf(Box(100, 400, 900, 1900)), siteIn(small, popUp))
        val moved = Box(0, 900, 1000, 2900)
        assertEquals("one-handed mode", listOf(Box(0, 900, 1000, 980), Box(0, 1100, 1000, 2900)), siteIn(moved))
        val other = plan(window(1, "browser", small, 2, focused = true, display = 2),
            sites = mapOf(1 to BlockedSite("social", "social.example", bar)))
        assertEquals("on another display", exact, other.covers.single().area)
        val video = plan(window(1, "browser", small, 2, focused = true, pip = true),
            sites = mapOf(1 to BlockedSite("social", "social.example", bar)))
        assertEquals("turning into picture-in-picture", listOf(small), video.covers.single().area)
        val withVideo = siteIn(small, bar, window(2, "maps", Box(600, 1200, 960, 1500), 3, pip = true))
        assertTrue("a small video beside it says nothing", withVideo.contains(belowBar.copy(bottom = 1200)))
    }

    @Test fun `the address bar keeps its height in half a screen`() {
        val half = AddressStrip(0, 120, 1000, 990)
        val notes = window(2, "notes", top, 1)
        assertEquals(listOf(Box(0, 1130, 1000, 2000)), siteIn(bottom, half, notes, divider))
        // Until the next reading the bar is known from before the browser came into this half, or changed its size.
        assertEquals(listOf(Box(0, 1010, 1000, 1090), Box(0, 1210, 1000, 2000)), siteIn(bottom, bar, notes, divider))
        assertEquals(listOf(Box(0, 820, 1000, 2000)), siteIn(Box(0, 700, 1000, 2000), half, notes))
        val growing = Box(50, 1060, 950, 1951)
        val covered = listOf(Box(50, 1160, 950, 1951))
        assertEquals("still growing", covered, siteIn(growing, AddressStrip(0, 111, 1000, 990), notes, divider))
        assertEquals("the other half is not listed yet", covered, siteIn(growing, AddressStrip(0, 111, 1000, 990)))
    }

    @Test fun `the address bar keeps its height when the phone is turned`() {
        fun area(box: Box, bar: AddressStrip) = WindowPlanner.plan(listOf(window(1, "browser", box, 1, focused = true)),
            blockList, box, sites = mapOf(1 to BlockedSite("social", "social.example", bar))).covers.single().area
        val side = Box(0, 0, 2000, 1000)
        assertEquals(listOf(Box(0, 120, 2000, 1000)), area(side, AddressStrip(0, 120, 1000, 2000)))
        assertEquals(listOf(Box(0, 120, 1000, 2000)), area(screen, AddressStrip(0, 120, 2000, 1000)))
    }

    @Test fun `an address bar at the bottom stays at the bottom`() {
        val low = AddressStrip(1800, 1950, 1000, 2000)
        assertEquals(listOf(Box(0, 0, 1000, 1800), Box(0, 1950, 1000, 2000)), siteIn(screen, low))
        assertEquals("while it opens", listOf(Box(0, 0, 1000, 1800), Box(0, 1950, 1000, 2000)), siteIn(Box(100, 300, 900, 1900), low))
        assertEquals("in half a screen", listOf(Box(0, 1010, 1000, 1800), Box(0, 1950, 1000, 2000)),
            siteIn(bottom, low, window(2, "notes", top, 1), divider))
        val turned = WindowPlanner.plan(listOf(window(1, "browser", Box(0, 0, 2000, 1000), 1)), blockList, Box(0, 0, 2000, 1000),
            sites = mapOf(1 to BlockedSite("social", "social.example", low)))
        assertEquals("when the phone is turned", listOf(Box(0, 0, 2000, 800), Box(0, 950, 2000, 1000)), turned.covers.single().area)
    }

    @Test fun `a blocked site in picture-in-picture is covered whole and closed`() {
        val small = Box(600, 1200, 960, 1500)
        val site = BlockedSite("video", "video.example", AddressStrip(0, 50, 360, 300))
        val plan = plan(window(1, "notes", screen, 1), window(2, "browser", small, 2, pip = true), sites = mapOf(2 to site))
        assertEquals(listOf(2), plan.dismiss)
        assertEquals(listOf(small), plan.covers.single().area)
        assertNull(plan.home)
    }

    @Test fun `a blocked browser goes Home whatever it shows`() {
        val site = BlockedSite("video", "video.example", AddressStrip(0, 100, 1000, 2000))
        val plan = plan(window(1, "social", screen, 1), sites = mapOf(1 to site))
        assertEquals(listOf("social"), plan.blocked)
        assertTrue(plan.covers(500, 50))
    }

    /** Every way to stack three windows: nothing blocked stays in view and nothing allowed is hidden. */
    @Test fun `no arrangement covers an allowed app or misses a blocked one`() {
        val apps = listOf("social", "video", "notes", "home", null)
        val places = listOf(screen, top, bottom, Box(200, 300, 700, 1300), Box(600, 1200, 960, 1500))
        val choices = apps.flatMap { app -> places.map { app to it } }
        val points = (25 until 1000 step 150).flatMap { x -> (25 until 2000 step 150).map { x to it } }
        fun ScreenWindow.at(x: Int, y: Int) =
            area.any { x >= it.left && x < it.right && y >= it.top && y < it.bottom }

        for (a in choices) for (b in choices) for (c in choices) {
            val windows = listOf(a, b, c).mapIndexed { i, (app, box) -> window(i, app, box, i) } + statusBar
            val plan = plan(*windows.toTypedArray())
            val inFront = points.groupBy { (x, y) -> windows.lastOrNull { it.at(x, y) } }
            for ((front, visible) in inFront) {
                if (front == null) continue
                val covered = visible.count { (x, y) -> plan.covers(x, y) }
                when {
                    front.app in blockList.apps -> assertEquals("$windows", visible.size, covered)
                    // The launcher and an app that is all but gone are covered on the way Home.
                    plan.home == null -> assertEquals("$windows", 0, covered)
                    front.kind == Kind.SYSTEM -> assertEquals("$windows", 0, covered)
                    front.app != "home" -> assertTrue("$windows",
                        visible.size * 4 < points.count { (x, y) -> front.at(x, y) })
                }
            }
        }
    }
}
