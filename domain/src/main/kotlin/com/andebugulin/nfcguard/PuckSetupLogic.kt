package com.andebugulin.nfcguard

/** Creates setup configuration only. Pairing does not activate a block. */
object PuckSetupLogic {
    data class Created(val state: AppState, val modeId: String)

    fun create(
        state: AppState, id: String, apps: List<String>, tagId: String,
        focusName: String, tagName: String
    ): Created? {
        val allowedApps = apps.filter { it.isNotBlank() && it !in BlockDecider.CRITICAL_SYSTEM_APPS }.distinct()
        if (allowedApps.isEmpty() || tagId.isBlank() || tagId == "ANY" ||
            state.modes.any { it.id == id || tagId in it.effectiveNfcTagIds }
        ) return null

        fun uniqueName(base: String, names: List<String>): String {
            if (names.none { it.equals(base, ignoreCase = true) }) return base
            return generateSequence(2) { it + 1 }.map { "$base $it" }
                .first { candidate -> names.none { it.equals(candidate, ignoreCase = true) } }
        }

        val mode = Mode(id, uniqueName(focusName, state.modes.map { it.name }), allowedApps,
            nfcTagIds = listOf(tagId), tapToToggle = true)
        val tags = if (state.nfcTags.any { it.id == tagId }) state.nfcTags else {
            state.nfcTags + NfcTag(tagId, uniqueName(tagName, state.nfcTags.map { it.name }))
        }
        return Created(state.copy(modes = state.modes + mode, nfcTags = tags), mode.id)
    }
}
