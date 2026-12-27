package com.andebugulin.nfcguard.ui.nfc

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.StickerReplacement

/** Owned by the ViewModel, so an unverified ID never goes to saved instance state. */
internal class StickerSwap(val plan: StickerReplacement) {
    enum class Step { PROTECTED, SCAN, LIFT, VERIFIED, SAVING, DONE, TESTING, TESTED, STALE }
    enum class Hint { UNREADABLE, ORIGINAL, IN_USE, DIFFERENT, TOO_SOON }
    var step by mutableStateOf(if (plan.requiresChallenge) Step.PROTECTED else Step.SCAN)
        private set
    var hint by mutableStateOf<Hint?>(null)
        private set
    private var candidate: String? = null
    private var lastRead by mutableStateOf<Long?>(null)
    val readyAt: Long get() = lastRead?.let { it + TapPractice.LIFT_MS } ?: 0L
    // Keep mismatch and unreadable warnings until another scan. Only a lift can resolve an echo.
    val awaitingLift: Boolean get() = when (step) {
        Step.LIFT -> true
        Step.SCAN -> hint == Hint.TOO_SOON
        Step.TESTING -> hint == null || hint == Hint.TOO_SOON
        else -> false
    }
    var receivedScan = false
        private set
    private var challengePassed = false

    fun approve() {
        if (step != Step.PROTECTED) return
        challengePassed = true
        step = Step.SCAN
    }

    fun retry() {
        if (step != Step.LIFT && step != Step.VERIFIED) return
        candidate = null
        hint = null
        step = Step.SCAN
    }

    fun read(id: String, now: Long) {
        receivedScan = true
        val previous = lastRead
        if (previous != null && now < previous) return
        val tooSoon = now < readyAt
        lastRead = now
        if (step == Step.TESTING) {
            hint = when {
                tooSoon -> Hint.TOO_SOON
                id.isBlank() -> Hint.UNREADABLE
                id == plan.sticker.id -> Hint.ORIGINAL
                id != candidate -> Hint.DIFFERENT
                else -> {
                    candidate = null
                    step = Step.TESTED
                    null
                }
            }
            return
        }
        if (step != Step.SCAN && step != Step.LIFT) return
        val issue = when (plan.problem(id)) {
            StickerReplacement.Problem.UNREADABLE -> Hint.UNREADABLE
            StickerReplacement.Problem.ORIGINAL -> Hint.ORIGINAL
            StickerReplacement.Problem.IN_USE -> Hint.IN_USE
            null -> if (candidate != null && candidate != id) Hint.DIFFERENT else null
        }
        when {
            issue != null -> {
                retry()
                hint = issue
            }
            tooSoon -> hint = Hint.TOO_SOON
            candidate == null -> {
                candidate = id
                hint = null
                step = Step.LIFT
            }
            else -> {
                hint = null
                step = Step.VERIFIED
            }
        }
    }

    fun startSaving(): Boolean {
        if (step != Step.VERIFIED) return false
        step = Step.SAVING
        return true
    }

    fun update(current: AppState): AppState? {
        if (step != Step.SAVING) return null
        return plan.replace(current, candidate ?: return null, challengePassed)
    }

    fun finish(saved: Boolean) {
        if (!saved) candidate = null
        step = if (saved) Step.DONE else Step.STALE
    }

    /** A queued scan or an echo from saving can't count as an intentional test. */
    fun beginTest(now: Long) {
        if (step != Step.DONE || candidate == null) return
        lastRead = maxOf(now, lastRead ?: now)
        step = Step.TESTING
    }
}
