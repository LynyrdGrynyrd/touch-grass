package com.andebugulin.nfcguard.ui.nfc

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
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
class TapPracticeTest {
    @get:Rule val compose = createComposeRule()

    @Test fun onlyKnownModelsGetApproximateGuidanceAndReportedPointsAlwaysWin() {
        fun zone(model: String) = searchZone(emptyList(), "Samsung", model)
        for (family in listOf(901, 906, 908, 911, 916, 918))
            assertEquals(SearchZone.MIDDLE, zone("SM-S${family}0"))
        for (family in listOf(921, 926, 928, 931, 936, 938))
            assertEquals(SearchZone.UPPER, zone("sm-s${family}U1"))
        assertEquals(SearchZone.UPPER, zone("SM-S928B/DS"))
        for (model in listOf("SM-S921", "SM-S921B-unknown", "SM-F946B", "SM-S721B", "Galaxy S24"))
            assertNull(zone(model))
        assertNull(searchZone(emptyList(), "unrelated", "SM-S928B"))
        assertNull(searchZone(listOf(AntennaPoint(.4f, .7f)), "Samsung", "SM-S928B"))
    }

    @Test fun aHeldStickerNeedsAQuietSecondBetweenEachOfThreeReads() {
        val practice = TapPractice()
        for (time in listOf(10L, 500L, 1400L, 2399L)) practice.read("aa", "Kitchen", time)
        assertEquals(1, practice.result.count)
        practice.read("aa", "Kitchen", 3399L)
        assertEquals(2, practice.result.count)
        practice.read("aa", "Kitchen", 4400L)
        val complete = practice.result
        assertEquals(3, complete.count)
        practice.read("aa", "Kitchen", 6000L)
        assertEquals(complete, practice.result)
        practice.finish(20_000)
        assertEquals(PracticeResult(), practice.result)
        assertTrue(practice.consumeExitEcho(20_999))
        assertTrue(practice.consumeExitEcho(21_510))
        assertFalse(practice.consumeExitEcho(22_510))
        assertFalse(practice.consumeExitEcho(22_550))
    }

    @Test fun changingIdsRestartCountingAndEmptyReadsNeverCount() {
        val practice = TapPractice()
        practice.read("aa", "Kitchen", 1L)
        practice.read("bb", null, 1500L)
        assertEquals(PracticeResult(1, null, true, 1500L), practice.result)
        practice.read("", null, 2800L)
        assertTrue(practice.result.unreadable)
        assertEquals(0, practice.result.count)
        practice.read("bb", null, 4000L)
        assertEquals(PracticeResult(1, null, false, 4000L), practice.result)
    }

    @Test fun onlyLeavingAfterAReadArmsTheGuardAndAnUnreadableTagBreaksAStreak() {
        val practice = TapPractice()
        practice.begin()
        practice.finish(0)
        assertFalse(practice.consumeExitEcho(20))
        practice.begin()
        practice.read("aa", "Desk", 100L)
        practice.read("aa", "Desk", 1300L)
        practice.read("", null, 2500L)
        assertNull(practice.result.name)
        practice.read("aa", "Desk", 4000L)
        assertEquals(1, practice.result.count)
        practice.read("", null, 5500L)
        practice.clear()
        practice.finish(40_000L)
        assertTrue(practice.consumeExitEcho(40_020L))
    }

    @Test fun androidCoordinatesFaceTheDisplayAndAmbiguousLayoutsGetNoPin() {
        val points = listOf(75 to 20, 75 to 20, 0 to 200, -1 to 50, 90 to 201)
        assertEquals(listOf(AntennaPoint(.75f, .1f), AntennaPoint(0f, 1f)),
            antennaPoints(100, 200, false, points))
        assertTrue(antennaPoints(100, 200, true, points).isEmpty())
        assertTrue(antennaPoints(200, 100, false, points).isEmpty())
        assertTrue(antennaPoints(0, 0, false, points).isEmpty())
    }

    @Test fun largeTextHasReadableDirectionsNamedProgressAndAccessibleReset() {
        val practice = TapPractice()
        compose.setContent {
            MinimalistTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                    TapCheckScreen(practice.result, NfcAvailability.READY, practice::clear, {},
                        listOf(AntennaPoint(.84f, .28f)))
                }
            }
        }
        compose.onNodeWithText("top right", substring = true).performScrollTo().assertIsDisplayed()
        compose.runOnIdle { practice.read("04abcdef", "Desk", 1L) }
        compose.onNodeWithText("Desk  ·  1 of 3 taps").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("04abcdef", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Test again").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("0 of 3 taps").performScrollTo().assertIsDisplayed()
    }

    @Test fun offAndUnavailableReadersNeverSuggestAWorkingReader() {
        val status = mutableStateOf(NfcAvailability.OFF)
        compose.setContent {
            TapCheckScreen(PracticeResult(), status.value, {}, {}, emptyList())
        }
        compose.onNodeWithText("0 of 3 taps").assertDoesNotExist()
        compose.onNodeWithText("Suggested search path").assertDoesNotExist()
        compose.runOnIdle { status.value = NfcAvailability.UNAVAILABLE }
        compose.onNodeWithText("0 of 3 taps").assertDoesNotExist()
        compose.runOnIdle { status.value = NfcAvailability.READY }
        compose.onNodeWithText("Suggested search path").performScrollTo().assertIsDisplayed()
    }
}
