package com.andebugulin.nfcguard.ui.nfc

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.andebugulin.nfcguard.ui.MinimalistTheme
import com.andebugulin.nfcguard.ui.puck.TapOutcome
import com.andebugulin.nfcguard.ui.puck.TapResponse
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
class TapResponsesScreenTest {
    @get:Rule val compose = createComposeRule()

    private val history = listOf(
        TapResponse(false, 0, TapOutcome.CONFIRMED),
        TapResponse(true, 108, TapOutcome.CONFIRMED),
        TapResponse(true, 3500, TapOutcome.TIMED_OUT),
        TapResponse(false, 25, TapOutcome.NEEDS_ACCESS),
        TapResponse(false, 5, TapOutcome.INTERRUPTED),
        TapResponse(true, 51, TapOutcome.CONFIRMED)
    )

    @Test fun medianSeparatesDirectionsExcludesUnconfirmedOutcomesAndRoundsHalfUp() {
        assertEquals(80L, history.confirmedMedian(true))
        assertEquals(0L, history.confirmedMedian(false))
        assertEquals(90L, (history + TapResponse(true, 90, TapOutcome.CONFIRMED)).confirmedMedian(true))
        assertNull(history.filterNot { it.outcome == TapOutcome.CONFIRMED }.confirmedMedian(true))
        assertNull(emptyList<TapResponse>().confirmedMedian(false))
    }

    @Test fun twoHundredPercentTextShowsReasonsAndCanClearTheList() {
        val entries = mutableStateOf(history)
        compose.setContent {
            MinimalistTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                    TapResponsesScreen(entries.value, { entries.value = emptyList() }, {})
                }
            }
        }
        for (text in listOf("3 of 6 confirmed", "80 ms", "No confirmation in time",
            "Review missing permissions", "The request changed")) {
            compose.onNodeWithText(text, substring = true).performScrollTo().assertIsDisplayed()
        }
        compose.onNodeWithText("3500 ms").assertDoesNotExist()
        compose.onNodeWithTag("response:clear").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("No puck taps yet").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("response:clear").assertDoesNotExist()
    }
}
