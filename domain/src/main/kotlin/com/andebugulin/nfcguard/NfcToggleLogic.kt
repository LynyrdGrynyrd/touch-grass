package com.andebugulin.nfcguard

/** A paired puck may toggle one opt-in, unscheduled mode without an unlock dialog. */
object NfcToggleLogic {
    enum class Outcome { USE_STOCK_UNLOCK, BLOCKED, UNBLOCKED, UNAVAILABLE }
    data class Decision(val state: AppState, val outcome: Outcome)

    fun apply(state: AppState, tagId: String): Decision {
        if (tagId.isBlank() || tagId == "ANY" || state.nfcTags.none { it.id == tagId }) {
            return Decision(state, Outcome.USE_STOCK_UNLOCK)
        }
        val linked = state.modes.filter { tagId in it.effectiveNfcTagIds }
        if (linked.none { it.tapToToggle }) return Decision(state, Outcome.USE_STOCK_UNLOCK)
        val mode = linked.singleOrNull()
        if (mode == null || PuckEligibility.issue(state, mode) != null) {
            return Decision(state, Outcome.UNAVAILABLE)
        }

        if (mode.id in state.activeModes) {
            val stopped = ModeActivationLogic.applyModeDeactivation(state, mode.id)
            return Decision(stopped.newState, Outcome.UNBLOCKED)
        }
        val started = ModeActivationLogic.applyModeActivation(state, mode.id, null)
        return if (started is ModeActivationLogic.ActivateModeResult.Activated) {
            Decision(started.newState, Outcome.BLOCKED)
        } else Decision(state, Outcome.UNAVAILABLE)
    }
}

/** Ignore duplicate Android dispatches; measure gaps with a monotonic clock. */
class NfcScanGate(private val quietMs: Long = 950) {
    private var lastTag: String? = null
    private var lastAt = 0L

    fun accept(tagId: String, nowMs: Long): Boolean {
        val duplicate = lastTag == tagId && nowMs - lastAt in 0 until quietMs
        lastTag = tagId
        lastAt = nowMs
        return !duplicate
    }
}
