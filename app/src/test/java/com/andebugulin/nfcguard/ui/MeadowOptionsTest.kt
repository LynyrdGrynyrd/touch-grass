package com.andebugulin.nfcguard.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import com.andebugulin.nfcguard.ui.home.MeadowOptions
import com.andebugulin.nfcguard.ui.puck.MeadowPreferences
import com.andebugulin.nfcguard.ui.puck.MeadowSeason
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w320dp-h540dp")
class MeadowOptionsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun discoveriesAreReversiblePreviewsAndRestoredLocally() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val preferences = MeadowPreferences(app)
        val stats = com.andebugulin.nfcguard.data.StatsRepository.getInstance(app)
        val before = stats.log.value
        val restore = StateRestorationTester(compose)
        restore.setContent {
            MinimalistTheme { MeadowOptions(preferences, previewSessions = 53) {} }
        }
        fun tap(name: String) = compose.onNodeWithTag("meadow:$name").performScrollTo().performClick()
        compose.onNodeWithText("A curious fox").assertExists()
        tap("light")
        compose.onNodeWithText("A sleepy fox").assertExists()
        tap("next")
        compose.onNodeWithText("Lantern bridge").assertExists()
        tap("next")
        restore.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Northern lights").assertExists()
        tap("light")
        compose.onNodeWithText("A rainbow").assertExists()
        tap("next")
        compose.onNodeWithText("Full bloom").assertExists()
        tap("previous")
        compose.onNodeWithText("Preview · 365 sessions").assertExists()
        compose.onNodeWithText("53 puck sessions completed.", substring = true).assertExists()
        assertEquals(before, stats.log.value)
    }

    @Test fun largeTextOffersAllSeasonsAndKeepsPreviewSeparateFromSavedSettings() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val preferences = MeadowPreferences(app)
        val restore = StateRestorationTester(compose)
        restore.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                MinimalistTheme { MeadowOptions(preferences) {} }
            }
        }
        fun option(name: String) = compose.onNodeWithTag("meadow:$name").performScrollTo().assertIsDisplayed()
        for (season in MeadowSeason.entries) {
            option(season.name).performClick().assertIsSelected()
            assertEquals(season, preferences.effectiveSeason)
        }
        option("motion").assertIsOn().performClick().assertIsOff()
        option("light").performClick()
        restore.emulateSavedInstanceStateRestore()
        compose.onNodeWithContentDescription("Winter at night, in full bloom").performScrollTo().assertIsDisplayed()
        assertFalse(MeadowPreferences(app).motion)
        assertEquals(MeadowSeason.WINTER, MeadowPreferences(app).season)
        option("auto").performClick().assertIsSelected()
        assertNull(MeadowPreferences(app).season)
    }
}
