package com.andebugulin.nfcguard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PuckEligibilityTest {
    private val puck = Mode("puck", "Puck", listOf("com.example.notes"), nfcTagIds = listOf("desk"), tapToToggle = true)
    private val tag = NfcTag("desk", "Desk")
    private val stock = Mode("regular", "Regular", listOf("com.example.browser"))
    private val base = AppState(modes = listOf(puck, stock), nfcTags = listOf(tag))

    @Test fun keepWorkingPuckOutOfSchedules() {
        val draft = base.copy(schedules = listOf(Schedule("s", "Work", TimeSlot(emptyList()), listOf(puck.id))))
        assertNull(PuckEligibility.issue(base, puck))
        assertEquals(PuckEligibility.Issue.SCHEDULED, PuckEligibility.issue(draft, puck))
        assertFalse(PuckEligibility.acceptsChange(base, draft))
        assertTrue(PuckEligibility.acceptsChange(draft, base))
    }

    @Test fun regularModesCanKeepTheirScheduleAndUnlockTag() {
        val different = stock.copy(nfcTagIds = listOf("spare"))
        val valid = base.copy(modes = listOf(puck, different), nfcTags = listOf(tag, NfcTag("spare", "Spare")),
            schedules = listOf(Schedule("s", "Work", TimeSlot(emptyList()), listOf(stock.id))))
        assertTrue(PuckEligibility.acceptsChange(base, valid))
        val shared = valid.copy(modes = listOf(puck, different.copy(nfcTagIds = listOf("desk"))))
        assertEquals(PuckEligibility.Issue.SHARED_TAG, PuckEligibility.issue(shared, puck))
        assertFalse(PuckEligibility.acceptsChange(valid, shared))
    }

    @Test fun catchMissingAndTimedTags() {
        val timed = puck.copy(tagUnlockLimits = mapOf("ANY" to 30L))
        assertEquals(PuckEligibility.Issue.TIMED_UNLOCK, PuckEligibility.issue(base, timed))
        assertEquals(PuckEligibility.Issue.PICK_ONE_REGISTERED_TAG,
            PuckEligibility.issue(base.copy(nfcTags = emptyList()), puck))
    }

    @Test fun avoidBlockingOurOwnAppEvenInAllowOnlyMode() {
        assertEquals(BlockDecider.Decision.ALLOW, BlockDecider.decide(
            currentApp = "org.touchgrass.nfcguard",
            isLauncher = false,
            activeModeIds = setOf(puck.id),
            blockedApps = emptySet(),
            blockMode = BlockMode.ALLOW_SELECTED
        ))
    }
}
