package com.andebugulin.nfcguard.ui.stats

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import com.andebugulin.nfcguard.DayStats
import com.andebugulin.nfcguard.StatsLog
import com.andebugulin.nfcguard.ui.MinimalistTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-w360dp-h800dp")
class WeeklyReflectionCardTest {
    @get:Rule val compose = createComposeRule()
    private val today = LocalDate.of(2026, 1, 7)

    private fun render(vararg records: Pair<String, DayStats>, scale: Float = 1f) {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                MinimalistTheme { StatsDashboard(StatsLog(records.toMap()), today) {} }
            }
        }
    }

    @Test fun changeWeekRefreshesTheObservationAndClosesTheQuestion() {
        render(
            "2026-01-04" to DayStats(mapOf("news" to 1)),
            "2026-01-05" to DayStats(mapOf("news" to 3)),
            "2026-01-07" to DayStats(mapOf("news" to 2))
        )
        compose.onNodeWithText("3 of 5 blocked attempts came on Monday.").assertIsDisplayed()
        compose.onNodeWithTag("stats_question").assertDoesNotExist()
        compose.onNodeWithTag("stats_reflection").performClick()
        compose.onNodeWithTag("stats_question").assertTextEquals("What was happening on Monday when you reached for your phone?")
        compose.onNodeWithTag("stats_day_2026-01-07").assertIsSelected()
        compose.onNodeWithText("LAST WEEK").performScrollTo().performClick()
        compose.onNodeWithText("One blocked attempt on Sunday.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("stats_question").assertDoesNotExist()
    }

    @Test fun tiesAndSparseActivityAreReportedWithoutChoosingAFavoriteDay() {
        render(
            "2026-01-04" to DayStats(recoveries = 1),
            "2026-01-05" to DayStats(mapOf("news" to 1)),
            "2026-01-06" to DayStats(mapOf("mail" to 1))
        )
        compose.onNodeWithText("Monday and Tuesday each had one blocked attempt.").assertIsDisplayed()
        compose.onNodeWithText("LAST WEEK").performClick()
        compose.onNodeWithText("No blocked attempts recorded.").performScrollTo().assertIsDisplayed()
    }

    @Test fun anEmptyWeekKeepsItsExistingEmptyState() {
        render("2026-01-05" to DayStats(nfcUnlocks = 1))
        compose.onNodeWithText("LAST WEEK").performClick()
        compose.onNodeWithText("No activity recorded for this week.").assertIsDisplayed()
        compose.onNodeWithTag("stats_reflection").assertDoesNotExist()
    }

    @Test @Config(qualifiers = "en-w320dp-h540dp")
    fun theQuestionCanBeReadAndClosedAtLargeTextSize() {
        render("2026-01-05" to DayStats(mapOf("news" to 2)), scale = 1.8f)
        compose.onNodeWithText("2 blocked attempts on Monday.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("stats_reflection").performScrollTo().performClick()
        compose.onNodeWithTag("stats_question").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("stats_reflection").performScrollTo().performClick()
        compose.onNodeWithTag("stats_question").assertDoesNotExist()
    }
}
