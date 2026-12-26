package com.andebugulin.nfcguard.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.andebugulin.nfcguard.ui.home.MeadowPanel
import com.andebugulin.nfcguard.widget.MeadowStatus
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w320dp-h560dp")
class MeadowPanelTest {
    @get:Rule val compose = createComposeRule()

    @Test fun onlyAnExplicitTapRequestsPlacementAndARefusalGivesManualSteps() {
        var requests = 0
        compose.setContent {
            MinimalistTheme { MeadowPanel(MeadowStatus.ON, 4, canPin = true) { requests++; false } }
        }
        assertEquals(0, requests)
        compose.onNodeWithTag("settings:pin").assertIsDisplayed().performClick()
        compose.onNodeWithTag("settings:pin").assertDoesNotExist()
        compose.onNodeWithText("Choose Widgets", substring = true).assertIsDisplayed()
        assertEquals(1, requests)
    }

    @Test fun unsupportedLauncherGetsInstructionsWithoutAPinRequest() {
        compose.setContent {
            MinimalistTheme { MeadowPanel(MeadowStatus.CHECK, 0, canPin = false) { error("unexpected request") } }
        }
        compose.onNodeWithTag("settings:pin").assertDoesNotExist()
        compose.onNodeWithText("Choose Widgets", substring = true).assertIsDisplayed()
    }
}
