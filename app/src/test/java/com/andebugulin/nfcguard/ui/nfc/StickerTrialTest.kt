package com.andebugulin.nfcguard.ui.nfc

import org.junit.Assert.*
import org.junit.Test

class StickerTrialTest {
    private val trial = StickerTrial()

    @Test fun onlyArmedAttemptsCountAndEveryReadExtendsTheLiftGuard() {
        trial.arm(0)
        trial.read("01", 10)
        assertTrue(trial.attempts.isEmpty())
        trial.begin(lastRead = 100)
        trial.arm(1_099)
        assertFalse(trial.armed)
        trial.read("01", 1_090)
        trial.arm(2_089)
        assertFalse(trial.armed)
        trial.arm(2_090)
        assertTrue(trial.armed)
        trial.read("02", 2_120)
        for (time in listOf(2_200L, 3_100L, 4_099L)) {
            trial.read("02", time)
            trial.arm(time)
            assertFalse(trial.armed)
        }
        // A read outside an attempt cannot establish or replace the reference.
        trial.read("03", 8_000)
        trial.arm(9_000)
        trial.read("02", 9_100)
        assertEquals(listOf(StickerAttempt.MATCH, StickerAttempt.MATCH), trial.attempts)
    }

    @Test fun firstValidIdAnchorsBothRunsAndNoRawValueEntersResults() {
        trial.begin()
        trial.select(StickerPlacement.MOUNTED)
        repeat(10) {
            val time = it * 2_000L
            trial.arm(time)
            trial.select(StickerPlacement.LOOSE)
            when (it) {
                0 -> trial.read("", time + 100)
                1 -> trial.missed(time + 100)
                4 -> trial.read("other-id", time + 100)
                else -> trial.read("private-id", time + 100)
            }
        }
        assertTrue(trial.complete)
        assertEquals(StickerPlacement.MOUNTED, trial.placement)
        assertEquals(7, trial.attempts.count { it == StickerAttempt.MATCH })
        assertEquals(StickerAttempt.UNREADABLE, trial.attempts[0])
        assertEquals(StickerAttempt.NO_RESPONSE, trial.attempts[1])
        assertEquals(StickerAttempt.OTHER_ID, trial.attempts[4])
        assertFalse(trial.attempts.toString().contains("private-id"))
        val firstRound = trial.attempts
        trial.arm(20_000)
        trial.missed(20_020)
        assertFalse(trial.armed)
        assertEquals(firstRound, trial.attempts)
        trial.compare()
        assertEquals(StickerPlacement.LOOSE, trial.placement)
        assertEquals(firstRound, trial.previous)
        trial.select(StickerPlacement.MOUNTED)
        assertEquals(StickerPlacement.LOOSE, trial.placement)
        repeat(10) {
            val time = 21_000L + it * 2_000L
            trial.arm(time)
            trial.read("other-id", time + 100)
        }
        trial.compare()
        assertEquals(firstRound, trial.previous)
        assertEquals(List(10) { StickerAttempt.OTHER_ID }, trial.attempts)

        trial.finish()
        assertFalse(trial.active)
        assertTrue(trial.previous.isEmpty())
        assertTrue(trial.attempts.isEmpty())
        trial.begin()
        trial.arm(0)
        trial.read("other-id", 10)
        assertEquals(StickerAttempt.MATCH, trial.attempts.single())
    }

    @Test fun silenceIsNeverATimeoutAndLateDeliveryDoesNotReplaceAMiss() {
        trial.begin()
        trial.arm(0)
        trial.arm(100_000)
        assertTrue(trial.armed)
        assertTrue(trial.attempts.isEmpty())
        trial.missed(110_000)
        trial.missed(110_010)
        trial.read("01", 110_020)
        trial.arm(111_000)
        assertFalse(trial.armed)
        trial.arm(111_020)
        trial.read("02", 111_100)
        assertEquals(listOf(StickerAttempt.NO_RESPONSE, StickerAttempt.MATCH), trial.attempts)
    }

    @Test fun staleDeliveriesAndCancelledAttemptsCannotMakeAnEntry() {
        trial.begin()
        trial.arm(10_000)
        trial.read("01", 9_999)
        trial.cancelAttempt()
        trial.read("01", 13_000)
        trial.compare()
        assertTrue(trial.attempts.isEmpty())
        assertFalse(trial.armed)
        trial.arm(15_000)
        trial.finish()
        trial.read("01", 16_000)
        assertTrue(trial.attempts.isEmpty())
        assertFalse(trial.armed)
    }
}
