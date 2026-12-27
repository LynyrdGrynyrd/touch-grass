package com.andebugulin.nfcguard.ui

import com.andebugulin.nfcguard.ui.modes.DurationInput
import com.andebugulin.nfcguard.ui.modes.DurationPurpose.ACTIVATION
import com.andebugulin.nfcguard.ui.modes.DurationPurpose.UNLOCK
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DurationInputTest {
    @Test fun `activation accepts three digits or an empty field and rejects invalid edits`() {
        assertEquals("123", ACTIVATION.acceptedEdit("123", hours = true))
        assertEquals("", ACTIVATION.acceptedEdit("", hours = false))
        assertNull(ACTIVATION.acceptedEdit("20m", hours = false))
        assertNull(ACTIVATION.acceptedEdit("1234", hours = true))
    }

    @Test fun `unlock filters non digits before applying its different field widths`() {
        assertEquals("12", UNLOCK.acceptedEdit("1h23", hours = true))
        assertEquals("123", UNLOCK.acceptedEdit("1m234", hours = false))
    }

    @Test fun `minutes may overflow an hour but cannot exceed a selected unlock limit`() {
        val input = DurationInput("", "130")
        assertEquals(130L, input.cappedAt(null))
        assertEquals(15L, input.cappedAt(15L))
        assertEquals(130L, DurationInput("2", "10").totalMinutes)
        assertEquals(0L, DurationInput("", "").totalMinutes)
    }

    @Test fun `each dialog keeps its presets and hides unlock options above the cap`() {
        assertEquals(listOf(15L, 30L, 60L, 120L), ACTIVATION.presetsUpTo(null))
        assertEquals(listOf(5L, 15L, 30L, 60L), UNLOCK.presetsUpTo(null))
        assertEquals(listOf(5L, 15L), UNLOCK.presetsUpTo(15L))
        assertEquals(emptyList<Long>(), UNLOCK.presetsUpTo(3L))
        assertEquals(DurationInput("2", "0"), DurationInput(120L))
    }
}
