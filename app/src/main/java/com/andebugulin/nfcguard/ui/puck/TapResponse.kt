package com.andebugulin.nfcguard.ui.puck

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal const val TAP_RESPONSE_LIMIT = 20

internal enum class TapOutcome { CONFIRMED, TIMED_OUT, NEEDS_ACCESS, INTERRUPTED }

/** Time from Android delivering a scan to the app observing an outcome. No wall time or identifiers. */
internal data class TapResponse(val starting: Boolean, val elapsedMs: Long, val outcome: TapOutcome)

/** Owned by TapFeedback on the ViewModel's main dispatcher. No persistence or background timer. */
internal class TapResponses {
    private class Pending(val starting: Boolean, val receivedAt: Long)
    private var pending: Pending? = null
    private val entries = MutableStateFlow(emptyList<TapResponse>())
    val values = entries.asStateFlow()

    fun begin(starting: Boolean, receivedAt: Long, now: Long) {
        finish(TapOutcome.INTERRUPTED, now)
        pending = Pending(starting, receivedAt)
    }

    fun finish(outcome: TapOutcome, now: Long) {
        val tap = pending ?: return
        pending = null
        val response = TapResponse(tap.starting, (now - tap.receivedAt).coerceAtLeast(0L), outcome)
        entries.value = listOf(response) + entries.value.take(TAP_RESPONSE_LIMIT - 1)
    }

    fun clear() {
        // A late confirmation still drives the app, but cannot repopulate a cleared history.
        pending = null
        entries.value = emptyList()
    }
}
