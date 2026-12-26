package com.andebugulin.nfcguard

/**
 * A review is a snapshot, never a mutable draft of settings. Apply only under
 * the repository write lock. A new schedule or session invalidates the review.
 */
class StickerReplacement private constructor(val reviewed: AppState, val sticker: NfcTag) {
    val linked = reviewed.modes.filter {
        sticker.id in it.effectiveNfcTagIds || sticker.id in it.tagUnlockLimits
    }
    val requiresChallenge = linked.any {
        it.id in reviewed.activeModes || it.id in reviewed.timedModeReactivations ||
            it.id in reviewed.pausedModeRemainingMs
    }
    enum class Problem { UNREADABLE, ORIGINAL, IN_USE }

    // Includes orphaned references from older imports. Replacing a sticker must
    // never silently connect a mode or acquire a different unlock limit.
    fun problem(id: String): Problem? = when {
        id.isBlank() || id.equals("ANY", ignoreCase = true) -> Problem.UNREADABLE
        sticker.id.equals(id, ignoreCase = true) -> Problem.ORIGINAL
        reviewed.nfcTags.any { it.id.equals(id, ignoreCase = true) } ||
            reviewed.modes.any { m ->
                m.effectiveNfcTagIds.any { it.equals(id, ignoreCase = true) } ||
                    m.tagUnlockLimits.keys.any { it.equals(id, ignoreCase = true) }
            } -> Problem.IN_USE
        else -> null
    }

    fun replace(current: AppState, id: String, challengePassed: Boolean): AppState? {
        if (current != reviewed || (requiresChallenge && !challengePassed) || problem(id) != null) return null
        val old = sticker.id
        val candidate = current.copy(
            nfcTags = current.nfcTags.map { if (it == sticker) it.copy(id = id) else it },
            modes = current.modes.map { mode ->
                if (mode !in linked) return@map mode
                mode.copy(
                    nfcTagId = null,
                    nfcTagIds = mode.effectiveNfcTagIds.map { if (it == old) id else it },
                    // mapKeys preserves explicit null (permanent) as distinct from an absent override.
                    tagUnlockLimits = mode.tagUnlockLimits.mapKeys { (key, _) -> if (key == old) id else key }
                )
            }
        )
        return candidate.takeIf { PuckEligibility.acceptsChange(current, it) }
    }

    companion object {
        fun review(state: AppState, id: String): StickerReplacement? {
            if (id.isBlank() || id.equals("ANY", ignoreCase = true)) return null
            val sticker = state.nfcTags.singleOrNull { it.id == id } ?: return null
            return StickerReplacement(state, sticker)
        }
    }
}
