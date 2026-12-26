package com.andebugulin.nfcguard.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.andebugulin.nfcguard.ui.home.TapSettings
import com.andebugulin.nfcguard.ui.puck.*
import java.io.File
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Compare native Android renders against reviewed images. No clock, network or device data. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rUS-w360dp-h560dp-mdpi")
class VisualBaselineTest {
    @get:Rule val compose = createComposeRule()

    @Test fun seasonalScenes() {
        val sheet = Bitmap.createBitmap(720, 328, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(android.graphics.Canvas(sheet))
        val scope = CanvasDrawScope()
        val scenes = listOf(56 to 7, 57 to 19, 50 to 14, 365 to 22)
        scenes.forEachIndexed { index, (sessions, hour) ->
            canvas.save()
            canvas.translate((index % 2) * 360f, (index / 2) * 164f)
            scope.draw(Density(1f), LayoutDirection.Ltr, canvas, Size(360f, 164f)) {
                drawMeadowFrame(MeadowSeason.entries[index], if (hour < 17) 1f else 0f,
                    sessions.toFloat(), .35f, MeadowDetails.forVisit(sessions, hour))
            }
            canvas.restore()
        }
        compare("seasons", sheet)
    }

    @Test fun afterATap() {
        lateinit var root: View
        lateinit var options: TapOptions
        compose.setContent {
            root = LocalView.current
            val context = LocalContext.current
            options = androidx.compose.runtime.remember { TapOptions(context) }
            MinimalistTheme {
                Box(Modifier.fillMaxSize().background(GrassPalette.Night).padding(16.dp)) {
                    TapSettings(options)
                }
            }
        }
        val home = compose.onNodeWithTag("settings:tap_home")
        val recap = compose.onNodeWithTag("settings:tap_recap")
        home.assertIsOff().assertHeightIsAtLeast(48.dp)
        recap.assertIsOn().assertHeightIsAtLeast(48.dp)
        val image = compose.runOnIdle {
            Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
                .also { root.draw(android.graphics.Canvas(it)) }
        }
        compare("choices", image)
        home.performClick()
        recap.performClick()
        compose.runOnIdle {
            val restored = TapOptions(root.context)
            assertTrue(restored.returnHome)
            assertFalse(restored.recap)
        }
    }

    @Config(qualifiers = "en-rUS-w320dp-h480dp-mdpi")
    @Test fun oversizedTextLeavesTheDiscoveryAndDoneInReach() {
        var done = false
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f), LocalMeadowMotion provides false) {
                MinimalistTheme {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
                        FinishCard(SessionFinish(1, "Evening reading", 84, 7, 50)) { done = true }
                    }
                }
            }
        }
        compose.onNodeWithText("A little fox has moved in").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("session:done").performScrollTo().assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp).performClick()
        assertTrue(done)
    }

    private fun compare(name: String, actual: Bitmap) {
        val output = File("build/reports/visual/$name.png")
        requireNotNull(output.parentFile).mkdirs()
        output.outputStream().use { check(actual.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        val reference = checkNotNull(javaClass.getResourceAsStream("/visual/$name.png")) {
            "Review $output and place an approved copy in src/test/resources/visual."
        }.use { requireNotNull(BitmapFactory.decodeStream(it)) }
        assertEquals(reference.width, actual.width)
        assertEquals(reference.height, actual.height)
        // Ignore tiny antialiasing differences across CPU variants. Large changes
        // to just one part of the artwork must still fail the comparison.
        val w = actual.width
        val h = actual.height
        fun pixels(b: Bitmap) = IntArray(w * h).also { b.getPixels(it, 0, w, 0, 0, w, h) }
        val a = pixels(actual)
        val b = pixels(reference)
        var different = 0
        for (i in a.indices) {
            fun channel(shift: Int) = abs((a[i] shr shift and 255) - (b[i] shr shift and 255))
            if (channel(0) > 16 || channel(8) > 16 || channel(16) > 16) different++
        }
        assertTrue("$different changed pixels in $output", different <= a.size / 200)
    }
}
