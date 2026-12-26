package com.andebugulin.nfcguard.ui

import android.graphics.Bitmap
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.FocusRitual
import com.andebugulin.nfcguard.Mode
import com.andebugulin.nfcguard.RitualWindow
import com.andebugulin.nfcguard.ui.modes.AppInfo
import com.andebugulin.nfcguard.ui.modes.RitualForm
import com.andebugulin.nfcguard.ui.modes.RitualPicker
import com.andebugulin.nfcguard.ui.modes.RitualPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w320dp-h540dp")
class FocusRitualsTest {
    @get:Rule val compose = createComposeRule()
    private val attempts = mutableListOf<FocusRitual>()
    private val news = AppInfo("News", "example.news", Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))

    private fun show(scale: Float = 1f, accept: Boolean = true): StateRestorationTester {
        val tester = StateRestorationTester(compose)
        val state = AppState(modes = listOf(Mode("other", "Bedtime", listOf("example.other"))))
        tester.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                MinimalistTheme {
                    RitualForm(RitualPreset.BEDTIME, state, listOf(news), onBack = {}) { draft, onResult ->
                        attempts.add(draft)
                        onResult(accept)
                    }
                }
            }
        }
        return tester
    }

    private fun chooseNews() {
        compose.onNodeWithTag("ritual:apps").performScrollTo().performClick()
        compose.onNodeWithTag(TestTags.ModeEditor.appRow(news.packageName)).performScrollTo().performClick()
        compose.onNodeWithTag("ritual:done").performClick()
    }

    @Test fun allPresetsCanBeReachedAtDoubleTextSize() {
        val choices = mutableListOf<RitualPreset>()
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                MinimalistTheme { RitualPicker(onBack = {}, onPick = { choices.add(it) }) }
            }
        }
        for (preset in RitualPreset.entries) {
            compose.onNodeWithTag("ritual:" + preset.name).performScrollTo().assertIsDisplayed().performClick()
        }
        assertEquals(listOf(RitualPreset.WORK, RitualPreset.STUDY, RitualPreset.FAMILY, RitualPreset.BEDTIME), choices)
    }

    @Test fun requiresAppsAndSavesOnlyOnExplicitConfirmationWithSchedulingOffByDefault() {
        show()
        compose.onNodeWithTag("ritual:save").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("ritual:schedule").assertIsOff()
        chooseNews()
        compose.onNodeWithTag("ritual:note").performScrollTo().performTextReplacement("Rest.")
        compose.onNodeWithTag("ritual:review").performScrollTo().assertTextContains("Bedtime 2 · Blocks 1 app")
        assertTrue(attempts.isEmpty())
        compose.onNodeWithTag("ritual:save").performScrollTo().assertIsEnabled().performClick()
        assertEquals(FocusRitual("Bedtime 2", "Rest.", listOf(news.packageName)), attempts.single())
    }

    @Test fun selectionReminderAndEditedDaysSurviveRotationAtDoubleTextSize() {
        val tester = show(scale = 2f)
        chooseNews()
        compose.onNodeWithTag("ritual:note").performScrollTo().performTextReplacement("Take a break.")
        compose.onNodeWithTag("ritual:schedule").performScrollTo().performClick()
        compose.onNodeWithTag(TestTags.Schedules.day(7)).performScrollTo().assertIsOn().performClick()
        tester.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag(TestTags.Schedules.day(7)).performScrollTo().assertIsOff()
        compose.onNodeWithTag("ritual:save").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(FocusRitual("Bedtime 2", "Take a break.", listOf(news.packageName),
            RitualWindow((1..6).toSet(), 1320, 420)), attempts.single())
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun clearingSearchAndAdjustingTheClockPreservesTheChosenAppsAndHours() {
        show()
        compose.onNodeWithTag("ritual:apps").performScrollTo().performClick()
        compose.onNodeWithTag("ritual:search").performTextInput("missing")
        compose.onNodeWithText("No matching apps").assertIsDisplayed()
        compose.onNodeWithContentDescription("Clear search").performClick()
        compose.onNodeWithTag(TestTags.ModeEditor.appRow(news.packageName)).performClick()
        compose.onNodeWithTag("ritual:done").performClick()
        compose.onNodeWithTag("ritual:schedule").performScrollTo().performClick()
        compose.onNodeWithText("22:00").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Increase by one").performClick()
        compose.onNodeWithTag(TestTags.TimePicker.SET).performClick()
        repeat(2) { compose.onNodeWithTag("ritual:schedule").performScrollTo().performClick() }
        compose.onNodeWithTag("ritual:save").performScrollTo().performClick()
        assertEquals(RitualWindow((1..7).toSet(), 1380, 420), attempts.single().window)
        assertEquals(listOf(news.packageName), attempts.single().apps)
    }

    @Test fun aFailedSaveLeavesTheDraftAvailableForCorrection() {
        show(accept = false)
        chooseNews()
        compose.onNodeWithTag("ritual:save").performScrollTo().performClick()
        compose.onNodeWithText("save this ritual", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("ritual:name").performScrollTo().performTextReplacement("Bedtime")
        compose.onNodeWithTag("ritual:save").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("ritual:name").performScrollTo().performTextReplacement("Evening")
        compose.onNodeWithTag("ritual:save").performScrollTo().assertIsEnabled().performClick()
        assertEquals(listOf("Bedtime 2", "Evening"), attempts.map { it.name })
    }
}
