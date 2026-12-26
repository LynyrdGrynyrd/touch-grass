package com.andebugulin.nfcguard.ui.puck

import android.app.AppOpsManager
import android.app.Application
import android.os.PowerManager
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.test.core.app.ApplicationProvider
import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.testing.grantOverlayPermission
import org.robolectric.Shadows.shadowOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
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

    private fun show(
        mode: Mode? = selected, ready: Boolean = true, scale: Float = 1f, needsReview: Boolean = false,
        nfc: NfcAvailability = NfcAvailability.READY, isOn: Boolean = mode != null,
        otherModes: List<String> = emptyList()
    ) {
        val log = StatsLog(mapOf(
            today.toString() to DayStats(mapOf("one" to 2, "two" to 1)),
            today.minusDays(6).toString() to DayStats(mapOf("one" to 4)),
            today.minusDays(7).toString() to DayStats(mapOf("one" to 10))
        ))
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                MinimalistTheme {
                    PuckDashboard(
                        mode = mode, isOn = isOn, otherModes = otherModes, needsReview = needsReview,
                        elapsedMinutes = 72L, readiness = Readiness(ready, ready), nfc = nfc,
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

    @Test
    @Config(qualifiers = "w320dp-h480dp")
    fun aNewRecapIsVisibleFromTheBottomAndLetsMeKeepReadingAfterRotation() {
        val finish = mutableStateOf<SessionFinish?>(null)
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                MinimalistTheme {
                    PuckDashboard(
                        mode = selected, isOn = finish.value == null, otherModes = emptyList(),
                        needsReview = false, elapsedMinutes = 42, readiness = Readiness(true, true),
                        nfc = NfcAvailability.READY, log = StatsLog(), today = today, finish = finish.value,
                        onSetup = {}, onModes = {}, onStats = {}, onSettings = {}, onControls = {}
                    )
                }
            }
        }
        compose.onNodeWithTag(TestTags.Home.NAV_MODES).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("tg_controls").assertIsNotDisplayed()
        val first = SessionFinish(1, selected.name, 42, 2, 50)
        compose.runOnIdle { finish.value = first }
        val headline = compose.onNodeWithText("Study time ended")
        headline.assertIsDisplayed()

        val done = compose.onNodeWithTag("session:done")
        done.performScrollTo().assertIsDisplayed()
        headline.assertIsNotDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        done.assertIsDisplayed()
        compose.runOnIdle { finish.value = first.copy(id = 2, sessions = 51) }
        headline.assertIsDisplayed()
    }

    @Test fun splitScreenReturnRechecksUsageAccessWithoutAnActivityRestart() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val ops = shadowOf(app.getSystemService(AppOpsManager::class.java))
        fun setUsage(mode: Int) {
            ops.setMode(AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), app.packageName, mode)
        }
        setUsage(AppOpsManager.MODE_ALLOWED)
        grantOverlayPermission()
        shadowOf(app.getSystemService(PowerManager::class.java)).setIgnoringBatteryOptimizations(app.packageName, true)
        val focused = mutableStateOf(true)
        compose.setContent {
            val host = LocalWindowInfo.current
            val window = remember(host) {
                object : WindowInfo by host {
                    override val isWindowFocused: Boolean get() = focused.value
                }
            }
            CompositionLocalProvider(LocalWindowInfo provides window) {
                Text(if (rememberReadiness(AppState()).permissions) "granted" else "missing")
            }
        }
        compose.onNodeWithText("granted").assertIsDisplayed()
        compose.runOnIdle { focused.value = false }
        compose.runOnIdle {
            setUsage(AppOpsManager.MODE_IGNORED)
            focused.value = true
        }
        compose.onNodeWithText("missing").assertIsDisplayed()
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

    @Test fun aPhoneWithoutNfcStillOffersModesAndSkipsPairing() {
        show(mode = null, nfc = NfcAvailability.UNAVAILABLE)
        compose.onNodeWithText("NFC unavailable").assertIsDisplayed()
        compose.onNodeWithTag("tg_setup").assertDoesNotExist()
        compose.onNodeWithTag(TestTags.Home.NAV_MODES).performScrollTo().performClick()
        assertEquals(listOf("modes"), actions)
    }

    @Test fun anActiveScheduleIsNamedWhenThePuckIsOff() {
        show(isOn = false, otherModes = listOf("Wind down"))
        compose.onNodeWithText("Puck mode is off").assertIsDisplayed()
        compose.onNodeWithText("Focus is off").assertDoesNotExist()
        compose.onNodeWithText("Wind down").performScrollTo().performClick()
        assertEquals(listOf("controls"), actions)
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
