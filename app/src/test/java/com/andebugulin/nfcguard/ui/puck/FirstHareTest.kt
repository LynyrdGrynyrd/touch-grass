package com.andebugulin.nfcguard.ui.puck

import android.graphics.Bitmap
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.andebugulin.nfcguard.ui.MinimalistTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rUS-w360dp-h720dp-mdpi")
class FirstHareTest {
    @get:Rule val compose = createComposeRule()
    private val greeting = "A white hare hopped in"

    @Test fun aStillRecapDescribesTheHareOnceAndKeepsTheMessageAcrossRotation() {
        val restore = StateRestorationTester(compose)
        restore.setContent {
            CompositionLocalProvider(LocalMeadowMotion provides false) {
                MinimalistTheme { FinishCard(SessionFinish(1, "Study", 12, 0, 5)) {} }
            }
        }
        fun checkGreeting() {
            compose.onNodeWithText(greeting).assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            compose.onNodeWithText("A new flower in your meadow").assertDoesNotExist()
            compose.onNodeWithContentDescription("A white hare", substring = true).assertDoesNotExist()
        }
        checkGreeting()
        restore.emulateSavedInstanceStateRestore()
        checkGreeting()
    }

    @Test fun withoutARecapOnlyTheFirstVisitGetsAGreeting() {
        val sessions = mutableIntStateOf(4)
        compose.setContent {
            MinimalistTheme { TapBanner(TapNotice(1, TapStage.ENDED, "Study"), sessions.intValue) {} }
        }
        compose.onNodeWithText("A new flower in your meadow").assertIsDisplayed()
        compose.runOnIdle { sessions.intValue = 5 }
        compose.onNodeWithText(greeting).assertIsDisplayed()
        for (count in listOf(6, 22, 39, 56)) {
            compose.runOnIdle { sessions.intValue = count }
            compose.onNodeWithText(greeting).assertDoesNotExist()
        }
    }

    @Test fun theHopIsBriefAndLeavesTheSameRestingHare() {
        fun frame(cue: Float, welcome: Boolean): Bitmap {
            val bitmap = Bitmap.createBitmap(360, 164, Bitmap.Config.ARGB_8888)
            CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr,
                Canvas(android.graphics.Canvas(bitmap)), Size(360f, 164f)) {
                drawMeadowFrame(MeadowSeason.SPRING, 0f, 5f, .16f, MeadowDetails.forVisit(5, 12), welcome, cue)
            }
            return bitmap
        }
        assertFalse(frame(.46f, true).sameAs(frame(.46f, false)))
        for (phase in listOf(0f, .1f, .7f, 1f)) {
            assertTrue(frame(phase, true).sameAs(frame(phase, false)))
        }
    }
}
