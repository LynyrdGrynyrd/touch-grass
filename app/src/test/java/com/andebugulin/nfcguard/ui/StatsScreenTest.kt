package com.andebugulin.nfcguard.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.andebugulin.nfcguard.DayStats
import com.andebugulin.nfcguard.StatsLog
import com.andebugulin.nfcguard.data.StatsRepository
import com.andebugulin.nfcguard.testing.cancelViewModel
import com.andebugulin.nfcguard.testing.grantOverlayPermission
import com.andebugulin.nfcguard.testing.resetAppStateRepository
import com.andebugulin.nfcguard.ui.stats.StatsDashboard
import com.andebugulin.nfcguard.ui.stats.StatsScreen
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h800dp")
class StatsScreenTest {
    @get:Rule val compose = createComposeRule()
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private lateinit var vm: GuardianViewModel

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        resetAppStateRepository()
        grantOverlayPermission()
        vm = GuardianViewModel(app)
    }

    @After fun tearDown() {
        cancelViewModel(vm)
        Dispatchers.resetMain()
    }

    @Test fun `shows both weeks and current counts in the redesigned chart`() {
        StatsRepository.getInstance(app).apply {
            recordBlockedAttempt("com.example.testapp")
            recordBlockedAttempt("com.example.testapp")
            recordNfcUnlock()
            recordRecovery()
        }
        compose.setContent { MinimalistTheme { StatsScreen(viewModel = vm, onBack = {}) } }
        listOf("STATS", "LAST WEEK", "THIS WEEK", "STOPPED 2", "TAG UNLOCKS 1", "EMERGENCY 1")
            .forEach { compose.onNodeWithText(it).assertIsDisplayed() }
    }

    private val wednesday = LocalDate.of(2026, 1, 7)
    private val example = StatsLog(mapOf(
        "2025-12-29" to DayStats(mapOf("News" to 2)),
        "2025-12-31" to DayStats(mapOf("Mail" to 4), nfcUnlocks = 1),
        "2026-01-04" to DayStats(mapOf("News" to 10)),
        "2026-01-05" to DayStats(mapOf("News" to 1), recoveries = 1),
        "2026-01-07" to DayStats(mapOf("Mail" to 2)),
        "2026-01-08" to DayStats(mapOf("Future" to 90))
    ))

    @Test fun `selecting a day shows only that date and switching weeks keeps its weekday`() {
        compose.setContent { MinimalistTheme { StatsDashboard(example, wednesday) {} } }
        compose.onNodeWithTag("stats_day_2026-01-07").assertIsSelected()
        compose.onNodeWithTag("stats_daily_totals").assertTextEquals("2 blocked attempts")
        compose.onNodeWithText("STOPPED 3").assertIsDisplayed()
        compose.onNodeWithTag("stats_day_2026-01-08").assertDoesNotExist()
        compose.onNodeWithText("Future").assertDoesNotExist()
        compose.onNodeWithTag("stats_day_2026-01-05").performClick()
        compose.onNodeWithTag("stats_daily_totals").assertTextEquals("1 blocked attempt · 1 recovery")
        compose.onNodeWithText("LAST WEEK").performClick()
        compose.onNodeWithTag("stats_day_2025-12-29").assertIsSelected()
        compose.onNodeWithText("STOPPED 16").assertIsDisplayed()
        compose.onNodeWithTag("stats_day_2025-12-31").performClick()
        compose.onNodeWithTag("stats_daily_totals").assertTextEquals("4 blocked attempts · 1 tag unlock")
        compose.onNodeWithTag("stats_day_2026-01-04").performClick()
        compose.onNodeWithText("THIS WEEK").performClick()
        compose.onNodeWithTag("stats_day_2026-01-07").assertIsSelected()
    }

    @Test fun `a day without activity has no stale app list and a new day follows the clock`() {
        val today = mutableStateOf(wednesday)
        compose.setContent { MinimalistTheme { StatsDashboard(example, today.value) {} } }
        compose.onNodeWithTag("stats_day_2026-01-06").performClick()
        compose.onNodeWithText("No activity recorded for this day.").assertIsDisplayed()
        compose.onNodeWithTag("stats_daily_totals").assertDoesNotExist()
        compose.runOnIdle { today.value = wednesday.plusDays(1) }
        compose.onNodeWithTag("stats_day_2026-01-08").assertIsSelected()
        compose.onNodeWithTag("stats_daily_totals").assertTextEquals("90 blocked attempts")
    }

    @Test fun `day and week independently reveal apps beyond the first three`() {
        val many = StatsLog(mapOf(wednesday.toString() to DayStats(
            mapOf("Messages" to 4, "News" to 3, "Mail" to 2, "Games" to 1))))
        compose.setContent { MinimalistTheme { StatsDashboard(many, wednesday) {} } }
        compose.onNodeWithTag("stats_daily_totals").assertTextEquals("10 blocked attempts")
        compose.onNodeWithText("Games").assertDoesNotExist()
        compose.onNodeWithTag("stats_daily_apps").performScrollTo().performClick()
        compose.onNodeWithText("Games").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("stats_daily_apps").performScrollTo().performClick()
        compose.onNodeWithText("Games").assertDoesNotExist()
        compose.onNodeWithTag("stats_weekly_apps").performScrollTo().performClick()
        compose.onNodeWithText("Games").performScrollTo().assertIsDisplayed()
    }

    @Test fun `old entries outside the two calendar weeks produce an honest empty state`() {
        compose.setContent { MinimalistTheme { StatsDashboard(example, wednesday.plusWeeks(3)) {} } }
        compose.onNodeWithText("No recent activity").assertIsDisplayed()
        compose.onNodeWithText("Attempts by app").assertDoesNotExist()
        compose.onNodeWithText("Your stats stay on this device.").performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w320dp-h540dp")
    fun `week and day selection stay usable on a small phone with large text`() {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.6f)) {
                MinimalistTheme { StatsDashboard(example, wednesday) {} }
            }
        }
        compose.onNodeWithText("LAST WEEK").performScrollTo().performClick()
        compose.onNodeWithTag("stats_day_2025-12-31").performScrollTo().assertIsSelected()
        compose.onNodeWithTag("stats_daily_totals").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Attempts by app").performScrollTo().assertIsDisplayed()
    }
}
