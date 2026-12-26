package com.andebugulin.nfcguard

import org.junit.Assert.*
import org.junit.Test

class StickerReplacementTest {
    private val puck = Mode("study", "Study", listOf("video"), nfcTagIds = listOf("aa"), tapToToggle = true)
    private val original = AppState(modes = listOf(puck), nfcTags = listOf(NfcTag("aa", "Desk"), NfcTag("bb", "Hall")))
    private fun plan(state: AppState = original) = requireNotNull(StickerReplacement.review(state, "aa"))

    @Test fun keepsTheActiveSessionAndRequiresTheExistingChallenge() {
        val active = original.copy(activeModes = setOf("study"), manuallyActivatedModes = setOf("study"),
            puckStartedAt = mapOf("study" to 123L))
        val plan = plan(active)
        assertTrue(plan.requiresChallenge)
        assertNull(plan.replace(active, "cc", false))
        val after = requireNotNull(plan.replace(active, "cc", true))
        assertEquals(active.copy(nfcTags = listOf(NfcTag("cc", "Desk"), NfcTag("bb", "Hall")),
            modes = listOf(puck.copy(nfcTagIds = listOf("cc")))), after)
        assertEquals(NfcToggleLogic.Outcome.UNBLOCKED, NfcToggleLogic.apply(after, "cc").outcome)
        assertEquals(NfcToggleLogic.Outcome.USE_STOCK_UNLOCK, NfcToggleLogic.apply(after, "aa").outcome)
    }

    @Test fun transfersEveryLimitIncludingExplicitNullAndKeepsOtherLinksAndTimers() {
        val study = puck.copy(tapToToggle = false, nfcTagIds = listOf("bb", "aa"),
            tagUnlockLimits = mapOf("aa" to 15L, "bb" to 8L))
        val night = Mode("night", "Night", listOf("news"), nfcTagId = "aa",
            tagUnlockLimits = mapOf("aa" to null, "ANY" to 3L))
        val state = original.copy(modes = listOf(study, night),
            schedules = listOf(Schedule("s", "Rest", TimeSlot(listOf(DayTime(2, 21, 0, 7, 0))), listOf("night"), true)),
            timedModeReactivations = mapOf("study" to 800L), pausedModeRemainingMs = mapOf("study" to 500L))
        assertNull(plan(state).replace(state, "cc", false))
        val after = requireNotNull(plan(state).replace(state, "cc", true))
        assertEquals(listOf("bb", "cc"), after.modes.first().effectiveNfcTagIds)
        assertEquals(mapOf("cc" to 15L, "bb" to 8L), after.modes.first().tagUnlockLimits)
        assertEquals(listOf("cc"), after.modes.last().effectiveNfcTagIds)
        assertEquals(mapOf("cc" to null, "ANY" to 3L), after.modes.last().tagUnlockLimits)
        assertNull(after.modes.last().getLimitForTag("cc"))
        assertEquals(state.copy(nfcTags = after.nfcTags, modes = after.modes), after)
    }

    @Test fun rejectsExistingReferencesWildcardsAndStaleReviews() {
        for (id in listOf("", " ", "ANY", "aa", "AA", "bb")) assertNull(plan().replace(original, id, true))
        val orphan = original.copy(modes = original.modes + Mode("other", "Other", emptyList(),
            nfcTagIds = listOf("dd"), tagUnlockLimits = mapOf("cc" to 5L)))
        for (id in listOf("cc", "dd")) assertNull(plan(orphan).replace(orphan, id, true))
        assertNull(plan().replace(original.copy(activeModes = setOf("study")), "cc", true))
        assertNull(plan().replace(original.copy(modes = listOf(puck.copy(name = "New"))), "cc", true))
        assertNull(StickerReplacement.review(original, "missing"))
    }

    @Test fun aSpareCanBeReplacedWithoutChangingRules() {
        val plan = requireNotNull(StickerReplacement.review(original, "bb"))
        assertFalse(plan.requiresChallenge)
        assertEquals(original.copy(nfcTags = listOf(NfcTag("aa", "Desk"), NfcTag("cc", "Hall"))),
            plan.replace(original, "cc", false))
    }
}
