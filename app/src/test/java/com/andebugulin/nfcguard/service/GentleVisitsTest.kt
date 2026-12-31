package com.andebugulin.nfcguard.service

import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.BlockMode
import com.andebugulin.nfcguard.Mode
import org.junit.Assert.*
import org.junit.Test

class GentleVisitsTest {
    private val news = "com.example.news"
    private var now = 1000L
    private val visits = GentleVisits { now }
    private val study = Mode("study", "Study", listOf(news), intention = "Finish my sketch", gentle = true)
    private val late = Mode("bed", "Wind down", listOf(news))

    private fun GentleVisits.allows(app: String, inTouchGrass: Boolean) =
        visiting(setOf(app), inTouchGrass) == app

    private fun reason(vararg modes: Mode) = blockReason(
        AppState(modes = modes.toList(), activeModes = modes.map { it.id }.toSet()), news
    )!!

    @Test fun onlyAnExplicitChoiceAfterTenSecondsOpensTheApp() {
        val pause = visits.begin(news, fromOverlay = true)
        assertEquals(10_000L, visits.remaining(pause))
        now += 9999
        assertFalse(visits.enter(pause))
        assertFalse(visits.allows(news, false))
        now++
        assertEquals(0L, visits.remaining(pause))
        assertFalse(visits.allows(news, false))
        assertTrue(visits.enter(pause))
        assertFalse(visits.enter(pause))
        now += 299_999
        assertTrue(visits.allows(news, false))
        now++
        assertFalse(visits.allows(news, false))
    }

    @Test fun eachDeclaredLengthStartsAtApprovalAndAnotherVisitRequiresANewPause() {
        for (length in GentleVisits.Length.entries) {
            val pause = visits.begin(news, true, length)
            now += 17_000L
            assertTrue(visits.enter(pause))
            now += length.minutes * 60_000L - 1
            assertTrue(visits.allows(news, false))
            now++
            assertFalse(visits.allows(news, false))
            val again = visits.begin(news, true)
            assertEquals(10_000L, visits.remaining(again))
            visits.cancel(again)
            now += 10_000L
            assertFalse(visits.enter(again))
        }
    }

    @Test fun switchingAwayEndsTheVisitAndDoesNotPermitAnotherApp() {
        val pause = visits.begin(news, fromOverlay = true)
        now += 10_000
        assertTrue(visits.enter(pause))
        assertTrue(visits.allows(news, false))
        assertFalse(visits.allows("other", false))
        assertFalse(visits.allows(news, false))
    }

    @Test fun returningFromAccessibilityHomeAllowsJustOneShortLaunchWindow() {
        val pause = visits.begin(news, fromOverlay = false)
        now += 10_000
        assertFalse(visits.allows("org.touchgrass.nfcguard", true))
        assertTrue(visits.enter(pause))
        now += 2_900
        assertFalse(visits.allows("org.touchgrass.nfcguard", true))
        assertTrue(visits.allows(news, false))
        assertFalse(visits.allows("org.touchgrass.nfcguard", true))
        assertFalse(visits.allows(news, false))
        val another = visits.begin(news, fromOverlay = false)
        now += 10_000
        assertTrue(visits.enter(another))
        now += 3_000
        assertFalse(visits.allows("org.touchgrass.nfcguard", true))
        assertFalse(visits.allows(news, false))
    }

    @Test fun slowLaunchNeverLeavesPermissionForALaterVisit() {
        val pause = visits.begin(news, fromOverlay = false)
        now += 10_000
        assertTrue(visits.enter(pause))
        now += 3_000
        assertFalse(visits.allows(news, false))
    }

    @Test fun aVisitLastsWhileItsAppIsAnywhereInView() {
        assertTrue(visits.enter(visits.begin(news, fromOverlay = true).also { now += 10_000 }))
        assertEquals(news, visits.visiting(setOf("other", news), false))
        assertEquals(news, visits.current())
        assertEquals(300_000L, visits.remainingVisit())
        assertNull(visits.visiting(setOf("other"), false))
        assertNull(visits.current())
        assertNull(visits.remainingVisit())
    }

    @Test fun anUnclearMomentNeitherEndsNorExtendsAVisit() {
        val pause = visits.begin(news, fromOverlay = false)
        now += 10_000
        assertTrue(visits.enter(pause))
        assertNull("The app has not opened yet", visits.current())
        assertEquals(news, visits.visiting(setOf(news), false))
        now += 299_999
        assertEquals(news, visits.current())
        now++
        assertNull(visits.current())
        assertNull("An expired visit must not wake the monitor", visits.remainingVisit())
    }

    @Test fun newRulesLocksLeavingAndCancellationRetireOldPauses() {
        val first = visits.begin(news, true)
        val current = visits.begin(news, true)
        visits.cancel(first)
        now += 10_000
        assertFalse(visits.enter(first))
        assertTrue(visits.enter(current))
        visits.reset()
        assertFalse(visits.allows(news, false))
        val next = visits.begin(news, true)
        visits.allows("other", false)
        now += 10_000
        assertNull(visits.remaining(next))
        assertFalse(visits.enter(next))
        val stale = visits.begin(news, false)
        visits.reset()
        now += 10_000
        assertFalse(visits.enter(stale))
    }

    @Test fun onlyMatchingRemindersAppearAndStrictOrAllowOnlyRulesWin() {
        val unrelated = late.copy(blockedApps = listOf("music"), intention = "Sleep more")
        assertTrue(reason(study, unrelated).gentle)
        assertEquals(listOf("Finish my sketch"), reason(study, unrelated).intentions)
        assertFalse(reason(study, late).gentle)
        val second = late.copy(gentle = true, intention = "Finish my sketch")
        assertTrue(reason(study, second).gentle)
        assertEquals(listOf("Finish my sketch"), reason(study, second).intentions)
        val allowOnly = unrelated.copy(gentle = true, blockMode = BlockMode.ALLOW_SELECTED)
        assertFalse(reason(study, allowOnly).gentle)
        assertEquals(listOf("Sleep more"), reason(study, allowOnly).intentions)
    }
}
