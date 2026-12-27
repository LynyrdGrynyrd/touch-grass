package com.andebugulin.nfcguard.ui.nfc

import com.andebugulin.nfcguard.*
import org.junit.Assert.*
import org.junit.Test

class StickerSwapTest {
    private val state = AppState(modes = listOf(Mode("a", "Study", listOf("app"), nfcTagIds = listOf("aa"),
        tapToToggle = true)), nfcTags = listOf(NfcTag("aa", "Desk"), NfcTag("bb", "Hall")))
    private fun swap(state: AppState = this.state) = StickerSwap(StickerReplacement.review(state, "aa")!!)

    @Test fun oneQuietSecondGatesBothVerificationAndTheOptionalTest() {
        val swap = swap()
        swap.read("cc", 100)
        assertEquals(1100L, swap.readyAt)
        swap.read("cc", 1099)
        swap.read("cc", 1098) // A late callback must not bring the cue forward.
        assertEquals(2099L, swap.readyAt)
        assertEquals(StickerSwap.Step.LIFT, swap.step)
        assertEquals(StickerSwap.Hint.TOO_SOON, swap.hint)
        swap.read("cc", 2099)
        assertTrue(swap.startSaving())
        assertNotNull(swap.update(state))
        swap.finish(true)
        swap.beginTest(3000)
        assertEquals(4000L, swap.readyAt)
        swap.read("cc", 3999)
        assertEquals(4999L, swap.readyAt)
        assertEquals(StickerSwap.Step.TESTING, swap.step)
        swap.read("cc", 4999)
        assertEquals(StickerSwap.Step.TESTED, swap.step)
    }

    @Test fun noWriteForEchoesOrMixedIdsAndNoSecondCommit() {
        val trial = swap()
        trial.read("22", 0)
        trial.read("22", 850)
        trial.read("22", 1250)
        assertEquals(StickerSwap.Step.LIFT, trial.step)
        assertFalse(trial.startSaving())
        trial.read("23", 2300)
        assertEquals(StickerSwap.Hint.DIFFERENT, trial.hint)
        trial.read("22", 3500)
        assertFalse(trial.startSaving())
        trial.read("22", 4600)
        trial.read("33", 5800)
        assertNull(trial.update(state))
        assertTrue(trial.startSaving())
        assertFalse(trial.startSaving())
        val applied = trial.update(state)!!
        assertEquals("22", applied.nfcTags.first().id)
        trial.finish(true)
        assertNull(trial.update(state))
        assertEquals(StickerSwap.Step.DONE, trial.step)
    }

    @Test fun warningsNeverCompleteAnAttemptAndRetryClearsTheCandidate() {
        val trial = swap()
        for ((id, hint) in listOf("" to StickerSwap.Hint.UNREADABLE, "aa" to StickerSwap.Hint.ORIGINAL,
            "bb" to StickerSwap.Hint.IN_USE)) {
            trial.read(id, 0)
            assertEquals(hint, trial.hint)
            assertFalse(trial.startSaving())
        }
        trial.read("cc", 1100)
        trial.read("cc", 2200)
        trial.retry()
        trial.read("dd", 3300)
        assertEquals(StickerSwap.Step.LIFT, trial.step)
        assertFalse(trial.startSaving())
    }

    @Test fun aProtectedReviewDiscardsReadsBeforeTheChallengeAndRejectsChangedState() {
        val active = state.copy(activeModes = setOf("a"))
        val trial = swap(active)
        trial.read("cc", 100)
        trial.read("cc", 1500)
        assertEquals(StickerSwap.Step.PROTECTED, trial.step)
        trial.approve()
        trial.read("cc", 3000)
        assertFalse(trial.startSaving())
        trial.read("cc", 4100)
        assertTrue(trial.startSaving())
        assertNull(trial.update(state))
        assertEquals(setOf("a"), trial.update(active)!!.activeModes)
    }

    @Test fun onlyASavedStickerCanPassAnOptionalTestAfterAFreshLift() {
        val trial = swap()
        trial.read("cc", 0)
        trial.read("cc", 1200)
        trial.beginTest(1300)
        assertTrue(trial.startSaving())
        val saved = trial.update(state)!!
        trial.finish(true)
        trial.read("cc", 2400)
        trial.beginTest(2700)
        trial.read("cc", 2600) // queued before the button
        trial.read("cc", 3500)
        trial.read("cc", 4200)
        assertEquals(StickerSwap.Hint.TOO_SOON, trial.hint)
        trial.read("", 5300)
        assertEquals(StickerSwap.Hint.UNREADABLE, trial.hint)
        trial.read("aa", 6400)
        assertEquals(StickerSwap.Hint.ORIGINAL, trial.hint)
        trial.read("bb", 7500)
        assertEquals(StickerSwap.Hint.DIFFERENT, trial.hint)
        assertEquals(StickerSwap.Step.TESTING, trial.step)
        trial.read("cc", 8500)
        trial.read("aa", 9700)
        assertEquals(StickerSwap.Step.TESTED, trial.step)
        assertNull(trial.hint)
        assertFalse(trial.startSaving())
        assertNull(trial.update(saved))
    }

    @Test fun pausedSessionKeepsItsReturnTimeAndBreakLimitThroughAnOptionalTest() {
        val paused = state.copy(
            modes = listOf(state.modes.single().copy(tapToToggle = false, tagUnlockLimits = mapOf("aa" to 10L))),
            timedModeReactivations = mapOf("a" to 500_000L),
            pausedModeRemainingMs = mapOf("a" to 120_000L)
        )
        val trial = swap(paused)
        assertEquals(StickerSwap.Step.PROTECTED, trial.step)
        trial.approve()
        trial.read("ee", 0)
        trial.read("ee", 1100)
        assertTrue(trial.startSaving())
        assertNull(trial.update(paused.copy(timedModeReactivations = emptyMap())))
        val updated = trial.update(paused)!!
        trial.finish(true)
        trial.beginTest(1200)
        trial.read("ee", 2300)
        assertEquals(StickerSwap.Step.TESTED, trial.step)
        assertEquals(paused.timedModeReactivations, updated.timedModeReactivations)
        assertEquals(paused.pausedModeRemainingMs, updated.pausedModeRemainingMs)
        assertEquals(paused.activeModes, updated.activeModes)
        assertEquals(mapOf("ee" to 10L), updated.modes.single().tagUnlockLimits)
    }

    @Test fun staleSaveCanNeverPassAPracticeCheck() {
        val trial = swap()
        trial.read("cc", 0)
        trial.read("cc", 1100)
        assertTrue(trial.startSaving())
        trial.finish(false)
        trial.beginTest(1200)
        trial.read("cc", 2300)
        assertEquals(StickerSwap.Step.STALE, trial.step)
    }
}
