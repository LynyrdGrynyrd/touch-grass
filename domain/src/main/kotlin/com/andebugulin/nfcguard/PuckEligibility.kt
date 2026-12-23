package com.andebugulin.nfcguard

/** One definition for the mode editor, config writes, Home and actual NFC dispatch. */
object PuckEligibility {
    enum class Issue { PICK_ONE_REGISTERED_TAG, SHARED_TAG, TIMED_UNLOCK, SCHEDULED }

    fun issue(
        mode: Mode,
        modes: List<Mode>,
        registered: List<NfcTag>,
        isScheduled: Boolean
    ): Issue? {
        if (!mode.tapToToggle) return null
        if (isScheduled) return Issue.SCHEDULED
        val tag = mode.effectiveNfcTagIds.singleOrNull()
        if (tag.isNullOrBlank() || tag == "ANY" || registered.none { it.id == tag }) {
            return Issue.PICK_ONE_REGISTERED_TAG
        }
        if (modes.any { it.id != mode.id && tag in it.effectiveNfcTagIds }) return Issue.SHARED_TAG
        if (mode.getLimitForTag(tag) != null) return Issue.TIMED_UNLOCK
        return null
    }

    fun issue(state: AppState, mode: Mode): Issue? =
        issue(mode, state.modes, state.nfcTags, state.schedules.any { mode.id in it.linkedModeIds })

    /** Make old invalid configurations repairable without allowing a working puck to break. */
    fun acceptsChange(previous: AppState, candidate: AppState): Boolean {
        val previousModes = previous.modes.associateBy { it.id }
        return candidate.modes.none { mode ->
            val problem = issue(candidate, mode) ?: return@none false
            previousModes[mode.id]?.let { issue(previous, it) } != problem
        }
    }
}
