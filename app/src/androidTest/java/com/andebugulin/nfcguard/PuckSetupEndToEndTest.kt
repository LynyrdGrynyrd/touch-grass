package com.andebugulin.nfcguard

import android.os.SystemClock
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.andebugulin.nfcguard.harness.GuardianHarness
import com.andebugulin.nfcguard.nfc.MockNfcTag
import com.andebugulin.nfcguard.ui.modes.loadInstalledApps
import org.junit.After
import org.junit.Assert.assertEquals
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
        val app = requireNotNull(loadInstalledApps(harness.context)
            .filterNot { it.packageName == harness.context.packageName }
            .minByOrNull { it.appName.lowercase() })
        val activity = harness.launch()
        compose.onNodeWithTag("tg_setup").performScrollTo().performClick()
        compose.onNodeWithTag("tg_pair_continue").assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextInput(app.appName)
        val row = hasTestTag("tg_app_${app.packageName}")
        compose.waitUntil(10_000) { compose.onAllNodes(row).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(row).performClick()
        compose.onNodeWithContentDescription("Clear search").performClick()
        compose.onNodeWithText("1 app selected").assertExists()
        compose.onNodeWithTag("tg_pair_continue").assertIsEnabled().performClick()
        activity.recreate()
        compose.onNodeWithText("Pair your puck").assertExists()
        val tagId = "04a1b2c3"
        harness.tapNfcTag(tagId)
        compose.waitUntil(5_000) { harness.state.modes.singleOrNull()?.tapToToggle == true }
        assertEquals(listOf(app.packageName), harness.state.modes.single().blockedApps)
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
