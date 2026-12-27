package com.andebugulin.nfcguard.ui.nfc

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.andebugulin.nfcguard.ui.MinimalistTheme
import com.andebugulin.nfcguard.ui.puck.NfcAvailability
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w320dp-h480dp")
class StickerTrialScreenTest {
    @get:Rule val compose = createComposeRule()
    private val trial = StickerTrial()
    private val reader = mutableStateOf(NfcAvailability.READY)
    private fun show() = StateRestorationTester(compose).apply {
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                MinimalistTheme { StickerTrialScreen(trial, reader.value, trial::finish) }
            }
        }
    }

    private fun button(id: String) =
        compose.onNodeWithTag("trial:$id").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)

    @Test fun explicitlyReportedMissSurvivesRotationAtDoubleTextSize() {
        trial.begin()
        val state = show()
        button("MOUNTED").performClick().assertIsSelected()
        button("arm").performClick()
        state.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Tap the sticker now").performScrollTo().assertIsDisplayed()
        button("miss").performClick()
        compose.onNodeWithText("Miss recorded").performScrollTo().assertIsDisplayed()
        assertEquals(listOf(StickerAttempt.NO_RESPONSE), trial.attempts)
        assertEquals(StickerPlacement.MOUNTED, trial.placement)
    }

    @Test fun suspendedReaderDisarmsAndReturnsToExplicitReadyStep() {
        trial.begin()
        show()
        button("arm").performClick()
        compose.runOnIdle { reader.value = NfcAvailability.OFF }
        compose.onNodeWithTag("trial:miss").assertDoesNotExist()
        compose.runOnIdle {
            assertFalse(trial.armed)
            assertTrue(trial.attempts.isEmpty())
            reader.value = NfcAvailability.READY
        }
        button("arm").assertIsEnabled()
    }

    @Test fun resultsAndSecondPlacementRemainReachableWithoutShowingStickerIds() {
        trial.begin()
        repeat(10) { trial.arm(2_000L * it); trial.read("private-id", 2_000L * it + 20) }
        show()
        compose.onNodeWithText("10 of 10 matched").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("before you stick it down", substring = true).assertExists()
        button("compare").performClick()
        compose.runOnIdle {
            repeat(10) {
                val now = 25_000L + it * 2_000L
                trial.arm(now)
                if (it == 2) trial.missed(now + 20) else trial.read("private-id", now + 20)
            }
        }
        compose.onNodeWithText("9 of 10 matched").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Fewer reads matched", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("before you stick it down", substring = true).assertDoesNotExist()
        compose.onNodeWithText("private-id", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("trial:compare").assertDoesNotExist()
        button("finish").performClick()
        compose.runOnIdle { assertFalse(trial.active) }
    }
}
