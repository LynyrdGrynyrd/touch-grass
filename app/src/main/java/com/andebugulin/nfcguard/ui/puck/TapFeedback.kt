package com.andebugulin.nfcguard.ui.puck

import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.BlockDecider
import com.andebugulin.nfcguard.Mode
import com.andebugulin.nfcguard.service.BlockerService.Enforcement
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal const val TAP_CONFIRMATION_TIMEOUT_MS = 3_500L

internal enum class TapStage {
    STARTING, ENDING, STARTED, ENDED, CANCELLED, NEEDS_ACCESS, UNCONFIRMED, UNAVAILABLE, UNREADABLE, WRONG_TAG, UNLINKED, UNLOCK_ONLY
}

internal data class TapNotice(
    val id: Long,
    val stage: TapStage,
    val name: String,
    val remaining: List<String> = emptyList(),
    val atMillis: Long = 0L,
    val appCount: Int = 0,
    val allowList: Boolean = false
)

internal fun AppState.expectedRules() = Enforcement(activeModes, BlockDecider.ruleFor(this))

/**
 * One short-lived observation per deliberate tap. A matching service report is
 * required even when an earlier session used the exact same list of apps.
 * Kept in the ViewModel so recreation can neither repeat a pulse nor count twice.
 */
internal class TapFeedback(
    private val scope: CoroutineScope,
    private val state: StateFlow<AppState>,
    private val enforcement: StateFlow<Enforcement?>,
    private val idle: StateFlow<Boolean>,
    private val hasAccess: () -> Boolean,
    private val now: () -> Long,
    private val completed: () -> Unit
) {
    private val current = MutableStateFlow<TapNotice?>(null)
    val notice = current.asStateFlow()
    private var serial = 0L
    private var lastPulse = 0L
    private val confirmedStarts = mutableMapOf<String, Long>()

    fun dismiss() {
        // Only retire the presentation. Even if a different sticker is read,
        // finish accounting for a previously confirmed session as it stops.
        ++serial
        current.value = null
    }

    fun unreadable() = explain(TapStage.UNREADABLE, "")

    fun unavailable() = explain(TapStage.UNAVAILABLE, "")

    fun unmatched(sticker: String?, active: Boolean) {
        if (active) {
            val snapshot = state.value
            val puck = snapshot.modes.singleOrNull { it.id in snapshot.activeModes && it.tapToToggle }
            val tag = puck?.effectiveNfcTagIds?.singleOrNull()
            explain(TapStage.WRONG_TAG, snapshot.nfcTags.find { it.id == tag }?.name.orEmpty())
        } else if (sticker != null) explain(TapStage.UNLOCK_ONLY, sticker)
        else explain(TapStage.UNLINKED, "")
    }

    private fun explain(stage: TapStage, name: String) {
        dismiss()
        val info = TapNotice(serial, stage, name, atMillis = now())
        current.value = info
        scope.launch {
            delay(4_000)
            current.compareAndSet(info, null)
        }
    }

    fun toggled(mode: Mode, starting: Boolean, previouslyEnforced: Boolean, previousStart: Long? = null) {
        dismiss()
        val snapshot = state.value
        if ((mode.id in snapshot.activeModes) != starting) return
        val expected = snapshot.expectedRules()
        val stillOn = snapshot.modes.filter { it.id != mode.id && it.id in expected.modes }.map { it.name }
        val id = serial
        val wasOn = previouslyEnforced || (previousStart != null && confirmedStarts[mode.id] == previousStart)
        confirmedStarts.keys.retainAll(snapshot.activeModes)
        confirmedStarts.remove(mode.id)
        fun show(stage: TapStage) {
            if (id != serial) return
            current.value = TapNotice(id, stage, mode.name, stillOn, now(),
                expected.rule.apps.size, expected.rule.blockMode == com.andebugulin.nfcguard.BlockMode.ALLOW_SELECTED)
        }
        scope.launch {
            val empty = expected.modes.isEmpty()
            val check = launch {
                delay(180)
                show(if (starting) TapStage.STARTING else TapStage.ENDING)
            }
            val result = withTimeoutOrNull(TAP_CONFIRMATION_TIMEOUT_MS) {
                combine(state, enforcement, idle) { actual, report, stopped ->
                    when {
                        actual.expectedRules() != expected -> null
                        !empty && !hasAccess() -> TapStage.NEEDS_ACCESS
                        (if (empty) !stopped else report != expected) -> TapStage.UNCONFIRMED
                        starting -> TapStage.STARTED
                        wasOn -> TapStage.ENDED
                        else -> TapStage.CANCELLED
                    }
                }.first { it != TapStage.UNCONFIRMED }
            }
            check.cancel()
            if (state.value.expectedRules() != expected) {
                if (id == serial) current.value = null
                return@launch
            }
            val stage = result ?: TapStage.UNCONFIRMED
            if (stage == TapStage.STARTED) {
                snapshot.puckStartedAt[mode.id]?.let { confirmedStarts[mode.id] = it }
            }
            if (stage == TapStage.ENDED) completed()
            if (id != serial) return@launch
            show(stage)
            // Withdraw a message early if the user changes the rules or the
            // service loses confirmation while the message is visible.
            withTimeoutOrNull(if (stage == TapStage.NEEDS_ACCESS || stage == TapStage.UNCONFIRMED) 5_000L else 2_800L) {
                combine(state, enforcement, idle) { actual, report, stopped ->
                    actual.expectedRules() != expected || when (stage) {
                        TapStage.STARTED, TapStage.ENDED -> if (empty) !stopped else report != expected
                        TapStage.UNCONFIRMED -> if (empty) stopped else report == expected
                        else -> false
                    }
                }.first { it }
            }
            if (id == serial) current.value = null
        }
    }

    /** Called from the foreground only. Never replay an old cue after Android resumes the app. */
    fun takePulse(message: TapNotice, foreground: Boolean): Boolean {
        if (!foreground || message != current.value || message.id <= lastPulse ||
            message.stage !in setOf(TapStage.STARTED, TapStage.ENDED)) return false
        lastPulse = message.id
        return now() - message.atMillis in 0..900L
    }
}
