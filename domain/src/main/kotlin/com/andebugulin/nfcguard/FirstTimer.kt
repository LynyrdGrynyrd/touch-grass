package com.andebugulin.nfcguard

/** A first, sticker-free focus session. Reuse ordinary modes and their alarm lifecycle. */
object FirstTimer {
    private const val DURATION_MS = 5 * 60_000L

    fun available(state: AppState): Boolean =
        state.modes.isEmpty() && state.schedules.isEmpty() && state.activeModes.isEmpty() &&
            state.activeSchedules.isEmpty() && state.timedModeReactivations.isEmpty() &&
            state.timedModeDeactivations.isEmpty()

    fun start(state: AppState, id: String, name: String, app: String, now: Long): AppState? {
        if (!available(state) || now !in 0..(Long.MAX_VALUE - DURATION_MS)) return null
        val draft = FocusRitual(name, "", listOf(app))
        val configured = draft.addTo(state, id, "", now) ?: return null
        val result = ModeActivationLogic.applyModeActivation(configured, id, now + DURATION_MS)
        return (result as? ModeActivationLogic.ActivateModeResult.Activated)?.newState
    }
}
