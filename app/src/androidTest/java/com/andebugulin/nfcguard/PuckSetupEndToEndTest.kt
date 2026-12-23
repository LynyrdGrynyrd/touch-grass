package com.andebugulin.nfcguard

import android.os.SystemClock
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.andebugulin.nfcguard.harness.GuardianHarness
import com.andebugulin.nfcguard.nfc.MockNfcTag
import com.andebugulin.nfcguard.ui.modes.loadInstalledApps
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class PuckSetupEndToEndTest {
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

    @Test fun pickAppAndPairWithoutStartingBlockThenTapToToggle() {
        assumeTrue(MockNfcTag.isSupported())
        val app = loadInstalledApps(harness.context)
            .firstOrNull { it.packageName != harness.context.packageName } ?: return
        harness.launch()
        compose.onNodeWithTag("tg_setup").performClick()
        compose.onNode(hasSetTextAction()).performTextInput(app.appName)
        compose.onNodeWithText(app.appName).performClick()
        compose.onNodeWithTag("tg_pair_continue").performClick()
        val tagId = "04a1b2c3"
        harness.tapNfcTag(tagId)
        compose.waitUntil(5_000) { harness.state.modes.singleOrNull()?.tapToToggle == true }
        assertTrue(harness.state.activeModes.isEmpty())
        compose.onNodeWithText("Try the tap").assertExists()
        SystemClock.sleep(1_050)
        harness.tapNfcTag(tagId)
        compose.waitUntil(5_000) { harness.state.activeModes.isNotEmpty() }
        SystemClock.sleep(1_050)
        harness.tapNfcTag(tagId)
        compose.waitUntil(5_000) { harness.state.activeModes.isEmpty() }
    }
}
