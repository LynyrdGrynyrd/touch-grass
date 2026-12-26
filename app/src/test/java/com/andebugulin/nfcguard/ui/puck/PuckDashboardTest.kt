package com.andebugulin.nfcguard.ui.puck

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import com.andebugulin.nfcguard.BlockMode
import com.andebugulin.nfcguard.DayStats
import com.andebugulin.nfcguard.Mode
import com.andebugulin.nfcguard.StatsLog
import com.andebugulin.nfcguard.ui.MinimalistTheme
import com.andebugulin.nfcguard.ui.TestTags
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w392dp-h840dp")
class PuckDashboardTest {
    @get:Rule val compose = createComposeRule()
    private val selected = Mode("study", "Study time", listOf("example.one", "example.two"))
    private val today = LocalDate.of(2026, 2, 1)
    private val actions = mutableListOf<String>()

    private fun show(mode: Mode? = selected, ready: Boolean = true, scale: Float = 1f, needsReview: Boolean = false) {
        val log = StatsLog(mapOf(
            today.toString() to DayStats(mapOf("one" to 2, "two" to 1)),
            today.minusDays(6).toString() to DayStats(mapOf("one" to 4)),
            today.minusDays(7).toString() to DayStats(mapOf("one" to 10))
        ))
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                MinimalistTheme {
                    PuckDashboard(
                        mode = mode, isOn = mode != null, otherActive = false, needsReview = needsReview,
                        elapsedMinutes = 72L, readiness = Readiness(ready, ready), nfc = NfcAvailability.READY,
                        log = log, today = today, onSetup = { actions.add("setup") }, onModes = { actions.add("modes") },
                        onStats = { actions.add("stats") }, onSettings = { actions.add("settings") },
                        onControls = { actions.add("controls") }
                    )
                }
            }
        }
    }

    @Test fun activeSessionShowsElapsedTimeAndTodaysAttempts() {
        show()
        compose.onNodeWithText("1 h 12 min").assertIsDisplayed()
        compose.onNodeWithText("3 blocked attempts").assertIsDisplayed()
        compose.onNodeWithContentDescription("4, 0, 0, 0, 0, 0, 3", substring = true).assertExists()
        compose.onNodeWithTag(TestTags.Home.NAV_STATS).performClick()
        compose.onNodeWithTag(TestTags.Home.NAV_MODES).performScrollTo().performClick()
        assertEquals(listOf("stats", "modes"), actions)
    }

    @Test fun unconfirmedSessionOffersPermissionRepairInsteadOfACounter() {
        show(ready = false)
        compose.onNodeWithText("Focus requested").assertIsDisplayed()
        compose.onNodeWithText("1 h 12 min").assertDoesNotExist()
        compose.onNodeWithTag(TestTags.Home.SETTINGS).performScrollTo().performClick()
        assertEquals(listOf("settings"), actions)
    }

    @Test fun invalidPuckOffersRepairWithoutPromptingAnotherPairing() {
        show(mode = null, needsReview = true)
        compose.onNodeWithText("Check your puck").assertIsDisplayed()
        compose.onNodeWithText("No puck paired").assertDoesNotExist()
        compose.onNodeWithTag("tg_setup").assertDoesNotExist()
        compose.onNodeWithText("Review puck mode").performScrollTo().performClick()
        assertEquals(listOf("modes"), actions)
    }

    @Test fun allowListPreviewDescribesJustThisMode() {
        show(selected.copy(blockMode = BlockMode.ALLOW_SELECTED))
        compose.onNodeWithText("2 apps allowed").performClick()
        compose.onNodeWithText("Apps this mode allows").assertIsDisplayed()
        compose.onNodeWithText("Apps this mode blocks").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w320dp-h540dp")
    fun enlargedTextOnSmallScreenKeepsSetupAndControlsAccessible() {
        show(mode = null, scale = 1.6f)
        compose.onNodeWithTag("tg_controls").performClick()
        compose.onNodeWithTag("tg_setup").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithTag(TestTags.Home.NAV_MODES).performScrollTo().assertIsDisplayed().performClick()
        assertEquals(listOf("controls", "setup", "modes"), actions)
    }
}
