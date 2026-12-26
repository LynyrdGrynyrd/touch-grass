package com.andebugulin.nfcguard.ui.nfc

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal enum class StickerPlacement { LOOSE, MOUNTED }
internal enum class StickerAttempt { MATCH, OTHER_ID, UNREADABLE, NO_RESPONSE }

/**
 * The practice ViewModel owns this short-lived comparison. The first readable ID
 * anchors both placements. Nothing here can pair a tag or request a mode change.
 *
 * No response is an observation by the person testing the sticker. The phone
 * cannot infer it from silence, so there is no timer that records missed taps.
 */
internal class StickerTrial {
    private var reference: String? = null
    private var armedAt by mutableStateOf<Long?>(null)
    var active by mutableStateOf(false)
        private set
    var placement by mutableStateOf(StickerPlacement.LOOSE)
        private set
    var attempts by mutableStateOf(emptyList<StickerAttempt>())
        private set
    var previous by mutableStateOf(emptyList<StickerAttempt>())
        private set
    var readyAt by mutableLongStateOf(0L)
        private set

    val armed get() = armedAt != null
    val complete get() = attempts.size == COUNT
    val otherPlacement get() = if (placement == StickerPlacement.LOOSE) StickerPlacement.MOUNTED
        else StickerPlacement.LOOSE

    fun begin(lastRead: Long? = null) {
        finish()
        readyAt = lastRead?.plus(TapPractice.LIFT_MS) ?: 0L
        active = true
    }

    fun select(value: StickerPlacement) {
        if (active && previous.isEmpty() && attempts.isEmpty() && !armed) placement = value
    }

    fun arm(now: Long = SystemClock.elapsedRealtime()) {
        if (active && !armed && !complete && now >= readyAt) armedAt = now
    }

    fun cancelAttempt() {
        armedAt = null
    }

    fun read(id: String, now: Long) {
        if (!active) return
        // Even unarmed echoes extend the quiet period. Never apply an old
        // delivery to an attempt the user armed after that delivery.
        val quiet = now >= readyAt
        readyAt = maxOf(readyAt, now + TapPractice.LIFT_MS)
        val start = armedAt ?: return
        if (now < start || !quiet) return
        val outcome = when {
            id.isBlank() -> StickerAttempt.UNREADABLE
            reference != null && reference != id -> StickerAttempt.OTHER_ID
            else -> {
                reference = id
                StickerAttempt.MATCH
            }
        }
        armedAt = null
        attempts = attempts + outcome
    }

    fun missed(now: Long = SystemClock.elapsedRealtime()) {
        val start = armedAt ?: return
        if (now < start) return
        armedAt = null
        readyAt = now + TapPractice.LIFT_MS
        attempts = attempts + StickerAttempt.NO_RESPONSE
    }

    fun compare() {
        if (!complete || previous.isNotEmpty()) return
        previous = attempts
        attempts = emptyList()
        placement = otherPlacement
    }

    fun finish() {
        active = false
        reference = null
        armedAt = null
        readyAt = 0L
        placement = StickerPlacement.LOOSE
        attempts = emptyList()
        previous = emptyList()
    }

    companion object { const val COUNT = 10 }
}
