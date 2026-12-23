package com.andebugulin.nfcguard

import android.os.SystemClock
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import com.andebugulin.nfcguard.harness.GuardianHarness
import com.andebugulin.nfcguard.nfc.MockNfcTag
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class NfcToggleEndToEndTest {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var harness: GuardianHarness

    @Before fun setUp() {
        harness = GuardianHarness(compose)
        harness.resetToOnboardedHome()
    }

    @After fun tearDown() {
        harness.close()
        harness.resetToOnboardedHome()
    }

    @Test fun coldTagTapStartsBlockAndNextTapEndsIt() {
        assumeTrue(MockNfcTag.isSupported())
        val tag = NfcTag("04a1b2c3", "Puck")
        val mode = Mode("focus", "Focus", listOf(harness.aBlockableApp().packageName),
            nfcTagIds = listOf(tag.id), tapToToggle = true)
        harness.seedConfig(modes = listOf(mode), tags = listOf(tag))
        harness.tapNfcTagFromColdStart(tag.id)
        compose.waitUntil(5_000) { mode.id in harness.state.activeModes }
        SystemClock.sleep(1_050)
        harness.tapNfcTag(tag.id)
        compose.waitUntil(5_000) { mode.id !in harness.state.activeModes }
    }
}
