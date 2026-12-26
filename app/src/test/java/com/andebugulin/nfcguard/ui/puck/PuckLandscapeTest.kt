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
import org.junit.Assert.assertEquals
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

    private fun frame(
        daylight: Boolean,
        sessions: Int,
        season: MeadowSeason = currentMeadowSeason(),
        phase: Float? = null
    ): Bitmap {
        val image = Bitmap.createBitmap(360, 164, Bitmap.Config.ARGB_8888)
        CanvasDrawScope().draw(
            Density(1f), LayoutDirection.Ltr, Canvas(android.graphics.Canvas(image)), Size(360f, 164f)
        ) {
            if (phase == null) drawPuckLandscape(daylight, sessions, season)
            else drawMeadowFrame(season, if (daylight) 1f else 0f, meadowGrowth(sessions), phase)
        }
        return image
    }

    @Test fun calendarFollowsLocalMonthsAcrossTheNewYear() {
        assertEquals(listOf(
            MeadowSeason.WINTER, MeadowSeason.WINTER,
            MeadowSeason.SPRING, MeadowSeason.SPRING, MeadowSeason.SPRING,
            MeadowSeason.SUMMER, MeadowSeason.SUMMER, MeadowSeason.SUMMER,
            MeadowSeason.AUTUMN, MeadowSeason.AUTUMN, MeadowSeason.AUTUMN,
            MeadowSeason.WINTER
        ), (1..12).map { currentMeadowSeason(it) })
    }

    @Test fun eachSeasonHasBothLightingStatesAndReturnsToTheStaticWidgetFrame() {
        for (day in listOf(false, true)) {
            val previous = mutableListOf<Bitmap>()
            for (season in MeadowSeason.entries) {
                val still = frame(day, 8, season)
                assertTrue(previous.none { it.sameAs(still) })
                assertTrue(still.sameAs(frame(day, 8, season, phase = 0f)))
                assertTrue(still.sameAs(frame(day, 8, season, phase = 1f)))
                val moving = frame(day, 8, season, phase = .42f)
                assertFalse(still.sameAs(moving))
                assertTrue(moving.sameAs(frame(day, 8, season, phase = .42f)))
                previous.add(still)
            }
        }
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
            assertFalse(previous.sameAs(frame(day, 13)))
            assertTrue(frame(day, 365).sameAs(frame(day, Int.MAX_VALUE)))
        }
    }

    @Test fun everyDiscoveryChangesBothRestingScenesExactlyAtItsThreshold() {
        val milestones = listOf(12, 13, 25, 50, 100, 365)
        assertEquals(milestones, MeadowMilestone.entries.map { it.sessions })
        assertEquals(0, meadowScene(-1))
        assertEquals(365, meadowScene(Int.MAX_VALUE))
        for (day in listOf(false, true)) {
            for (count in milestones) {
                val dayOrNight = frame(day, count)
                assertFalse("Discovery $count must appear", frame(day, count - 1).sameAs(dayOrNight))
                assertTrue(dayOrNight.sameAs(frame(day, count, phase = 0f)))
                assertTrue(dayOrNight.sameAs(frame(day, count, phase = 1f)))
                assertFalse(dayOrNight.sameAs(frame(day, count, phase = .64f)))
                assertEquals(count, meadowScene(count))
                if (count >= 13) {
                    assertTrue(dayOrNight.sameAs(frame(day, count + 1)))
                    assertEquals(count, meadowScene(count + 1))
                }
            }
        }
    }

    @Test fun switchingFocusChangesTheLightAndReturnsToTheSameGarden() {
        val evening = frame(false, 4)
        assertFalse(evening.sameAs(frame(true, 4)))
        assertTrue(evening.sameAs(frame(false, 4)))
    }

    @Test fun sunsetWaitsForConfirmationAndNeverCarriesOverToAnotherMode() {
        val active = mutableStateOf(true)
        val waiting = mutableStateOf(false)
        val id = mutableStateOf("study")
        var daylight = false
        compose.setContent { daylight = confirmedDaylight(id.value, active.value, waiting.value) }
        compose.runOnIdle {
            assertTrue(daylight)
            active.value = false
            waiting.value = true
        }
        compose.runOnIdle {
            assertTrue(daylight)
            waiting.value = false
        }
        compose.runOnIdle {
            assertFalse(daylight)
            active.value = true
        }
        compose.runOnIdle {
            assertTrue(daylight)
            id.value = "bedtime"
            active.value = false
            waiting.value = true
        }
        compose.runOnIdle { assertFalse(daylight) }
    }

    @Test fun aBreezePlaysOnEntryAndContinuesAfterTheFocusChange() {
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
        assertFalse("The breeze must start on entry", initial.sameAs(snapshot()))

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
        val wind = snapshot()
        compose.mainClock.advanceTimeBy(4_000)
        val grown = snapshot()
        assertFalse("The meadow keeps moving after the flower opens", wind.sameAs(grown))
        assertFalse(initial.sameAs(grown))
        compose.mainClock.advanceTimeBy(1200)
        assertFalse("The breeze continues after the tap", grown.sameAs(snapshot()))
    }

    @Test fun reducingMotionDuringFlightSettlesTheSceneAndFurtherChangesAreImmediate() {
        val enabled = mutableStateOf(true)
        val day = mutableStateOf(true)
        lateinit var view: View
        compose.mainClock.autoAdvance = false
        compose.setContent {
            view = LocalView.current
            PuckLandscape(day.value, 8, MeadowSeason.SPRING, motion = enabled.value, playOnEntry = true)
        }
        fun snapshot() = compose.runOnIdle {
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also {
                view.draw(android.graphics.Canvas(it))
            }
        }
        fun advance() {
            compose.runOnIdle { Snapshot.sendApplyNotifications() }
            repeat(4) { compose.mainClock.advanceTimeByFrame() }
            compose.waitForIdle()
        }
        advance()
        compose.mainClock.advanceTimeBy(1_000)
        val moving = snapshot()
        compose.runOnIdle { enabled.value = false }
        advance()
        val still = snapshot()
        assertFalse(moving.sameAs(still))
        compose.mainClock.advanceTimeBy(1200)
        assertTrue(still.sameAs(snapshot()))
        compose.runOnIdle { day.value = false }
        advance()
        val night = snapshot()
        assertFalse(night.sameAs(still))
        compose.mainClock.advanceTimeBy(1200)
        assertTrue(night.sameAs(snapshot()))
    }
}
