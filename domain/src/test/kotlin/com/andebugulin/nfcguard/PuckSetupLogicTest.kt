package com.andebugulin.nfcguard

import org.junit.Assert.*
import org.junit.Test

class PuckSetupLogicTest {
    private val tagId = "abcd"
    private val apps = listOf("example.distracting")
    private fun setup(state: AppState, selected: List<String> = apps) =
        PuckSetupLogic.create(state, "new-id", selected, tagId, "Focus", "Puck")

    @Test fun pairingCreatesAWorkingToggleWithoutStartingIt() {
        val created = requireNotNull(setup(AppState()))
        assertEquals(setOf<String>(), created.state.activeModes)
        assertEquals(listOf(tagId), created.state.nfcTags.map { it.id })
        val on = NfcToggleLogic.apply(created.state, tagId)
        assertEquals(NfcToggleLogic.Outcome.BLOCKED, on.outcome)
        assertEquals(setOf(created.modeId), on.state.activeModes)
        assertEquals(created.state, NfcToggleLogic.apply(on.state, tagId).state)
    }

    @Test fun refusesSharedTagWithoutChangingExistingConfiguration() {
        val mode = Mode("existing", "Focus", apps, nfcTagIds = listOf(tagId))
        assertNull(setup(AppState(modes = listOf(mode), activeModes = setOf(mode.id))))
    }

    @Test fun reusesAnUnlinkedTagAndAvoidsModeNameCollisions() {
        val originalTag = NfcTag(tagId, "Desk")
        val existing = Mode("existing", "focus", apps)
        val created = requireNotNull(setup(AppState(modes = listOf(existing), nfcTags = listOf(originalTag))))
        assertEquals(listOf(originalTag), created.state.nfcTags)
        assertEquals(listOf("focus", "Focus 2"), created.state.modes.map { it.name })
    }

    @Test fun requiresARealTagAndAnAppThatCanBeBlocked() {
        assertNull(setup(AppState(), emptyList()))
        assertNull(setup(AppState(), listOf(BlockDecider.CRITICAL_SYSTEM_APPS.first())))
        assertNull(PuckSetupLogic.create(AppState(), "new", apps, "ANY", "Focus", "Puck"))
    }
}
