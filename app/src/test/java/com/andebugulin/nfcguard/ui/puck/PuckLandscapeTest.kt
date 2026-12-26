package com.andebugulin.nfcguard.ui.puck

import android.graphics.Bitmap
import android.view.View
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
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
@Config(qualifiers = "w360dp-h640dp-mdpi")
class PuckLandscapeTest {
    @get:Rule val compose = createComposeRule()

    private fun frame(daylight: Boolean, sessions: Int): Bitmap {
        val image = Bitmap.createBitmap(360, 164, Bitmap.Config.ARGB_8888)
        CanvasDrawScope().draw(
            Density(1f), LayoutDirection.Ltr, Canvas(android.graphics.Canvas(image)), Size(360f, 164f)
        ) {
            drawPuckLandscape(daylight, sessions)
        }
        return image
    }

    @Test fun eachOfTheFirstTwelveCompletionsChangesTheMeadowInBothLightingStates() {
        for (day in listOf(false, true)) {
            var previous = frame(day, 0)
            assertTrue(previous.sameAs(frame(day, -1)))
            for (sessions in 1..12) {
                val next = frame(day, sessions)
                assertFalse("Session $sessions", previous.sameAs(next))
                previous = next
            }
            assertTrue(previous.sameAs(frame(day, Int.MAX_VALUE)))
        }
    }

    @Test fun switchingFocusChangesTheLightAndReturnsToTheSameGarden() {
        val evening = frame(false, 4)
        assertFalse(evening.sameAs(frame(true, 4)))
        assertTrue(evening.sameAs(frame(false, 4)))
    }

    @Test fun aTapAnimatesOnceAndOpeningAnExistingGardenStartsAtRest() {
        val day = mutableStateOf(false)
        val sessions = mutableStateOf(4)
        lateinit var view: View
        compose.mainClock.autoAdvance = false
        compose.setContent {
            view = LocalView.current
            PuckLandscape(day.value, sessions.value)
        }
        fun snapshot() = compose.runOnIdle {
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also {
                view.draw(android.graphics.Canvas(it))
            }
        }

        repeat(4) { compose.mainClock.advanceTimeByFrame() }
        val initial = snapshot()
        compose.mainClock.advanceTimeBy(320)
        assertTrue(initial.sameAs(snapshot()))

        // Deliver the target change and let the tween receive its initial frame before
        // advancing elapsed time. The paused test clock cannot do this during waitForIdle.
        fun changeTarget(daylight: Boolean, count: Int) {
            compose.runOnIdle {
                day.value = daylight
                sessions.value = count
                Snapshot.sendApplyNotifications()
            }
            repeat(4) { compose.mainClock.advanceTimeByFrame() }
            compose.waitForIdle()
        }
        changeTarget(true, 4)
        compose.mainClock.advanceTimeBy(300)
        val sunrise = snapshot()
        compose.mainClock.advanceTimeBy(800)
        val daytime = snapshot()
        assertFalse("The daylight endpoint must change", initial.sameAs(daytime))
        assertFalse("The sunrise must start moving", initial.sameAs(sunrise))
        assertFalse("The sunrise must be in progress at 300 ms", sunrise.sameAs(daytime))

        changeTarget(false, 5)
        compose.mainClock.advanceTimeBy(1200)
        val grown = snapshot()
        assertFalse(initial.sameAs(grown))
        compose.mainClock.advanceTimeBy(1200)
        assertTrue(grown.sameAs(snapshot()))
    }
}
