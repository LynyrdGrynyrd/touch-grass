package com.andebugulin.nfcguard.ui.nfc

import com.andebugulin.nfcguard.*
import org.junit.Assert.*
import org.junit.Test

class StickerSwapTest {
    private val state = AppState(modes = listOf(Mode("a", "Study", listOf("app"), nfcTagIds = listOf("aa"),
        tapToToggle = true)), nfcTags = listOf(NfcTag("aa", "Desk"), NfcTag("bb", "Hall")))
    private fun swap(state: AppState = this.state) = StickerSwap(StickerReplacement.review(state, "aa")!!)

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
}
