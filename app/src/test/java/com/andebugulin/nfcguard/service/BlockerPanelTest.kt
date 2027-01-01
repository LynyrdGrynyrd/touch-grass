package com.andebugulin.nfcguard.service

import android.app.Activity
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.descendants
import androidx.test.core.app.ApplicationProvider
import androidx.compose.ui.graphics.toArgb
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.ui.GrassPalette
import com.andebugulin.nfcguard.ui.MainActivity
import java.time.Duration
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
class BlockerPanelTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun ViewGroup.button(label: Int) = descendants.filterIsInstance<Button>()
        .single { it.text == app.getString(label) }

    @Test fun eachActionOnlyNavigatesAndLeavesDismissalToTheService() {
        val panel = BlockerPanel(app) {}
        panel.button(R.string.tg_block_home).performClick()
        val home = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_MAIN, home.action)
        assertTrue(home.hasCategory(Intent.CATEGORY_HOME))
        assertTrue(home.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        panel.button(R.string.tg_block_open).performClick()
        val open = shadowOf(app).nextStartedActivity
        assertEquals(MainActivity::class.java.name, open.component?.className)
        assertTrue(open.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertNull(open.extras)
        assertEquals(View.VISIBLE, panel.visibility)
    }

    @Test fun changingTheReasonReplacesOldDetailsWithoutDismissingTheBlocker() {
        val panel = BlockerPanel(app)
        fun labels() = panel.descendants.filterIsInstance<TextView>()
            .filter { it.visibility == View.VISIBLE }.joinToString { it.text }
        val reason = BlockReason("example.hidden", false, listOf(BlockReason.Cause("Study", puck = "Desk")))
        panel.showReason(reason)
        assertTrue(labels().contains("Study · Tap Desk to end"))
        assertFalse(labels().contains("example.hidden"))
        panel.showReason(reason.copy(allowList = true, causes = listOf(BlockReason.Cause("Family"))))
        assertTrue(labels().contains("Family · Until unlocked"))
        assertTrue(labels().contains(app.getString(R.string.block_not_allowed)))
        assertFalse(labels().contains("Study"))
        panel.showReason(null)
        assertFalse(labels().contains("Family"))
        assertTrue(labels().contains(app.getString(R.string.tg_block_instructions)))
        assertEquals(View.VISIBLE, panel.visibility)
    }

    @Test fun aPersonalReminderAndPauseLeaveTheScreenWhenTheRuleChanges() {
        val panel = BlockerPanel(app)
        val reason = BlockReason("example.news", false, listOf(BlockReason.Cause("Study")),
            intentions = listOf("One chapter at a time"), gentle = true)
        panel.showReason(reason)
        val option = panel.descendants.filterIsInstance<GentlePauseView>().single()
        val note = panel.descendants.filterIsInstance<TextView>().single { it.text.contains("One chapter") }
        assertEquals(View.VISIBLE, note.visibility)
        assertEquals(View.VISIBLE, option.visibility)
        // This panel isn't backed by a service. It should explain the failure.
        panel.button(R.string.gentle_visit_begin).performClick()
        assertTrue(option.descendants.filterIsInstance<TextView>().any {
            it.text == app.getString(R.string.gentle_visit_failed)
        })
        panel.showReason(reason.copy(intentions = emptyList(), gentle = false))
        assertEquals(View.GONE, option.visibility)
        assertEquals(View.GONE, note.visibility)
        assertTrue(note.text.isEmpty())
    }

    @Test fun knownAppsUseFriendlyNamesAndExpiredTimersNeverPredictAnUnlock() {
        val pkg = "example.social"
        shadowOf(app.packageManager).installPackage(android.content.pm.PackageInfo().apply {
            packageName = pkg
            applicationInfo = android.content.pm.ApplicationInfo().apply {
                packageName = pkg
                nonLocalizedLabel = "Social"
            }
        })
        val reason = BlockReason(pkg, false, listOf(BlockReason.Cause("Study", endsAt = 1000L)))
        assertEquals("Social is blocked", reason.title(app))
        assertEquals("Study · Still active", reason.details(app, now = 1000L))
    }

    @Test fun missingLauncherGivesAGestureHint() {
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) = throw ActivityNotFoundException()
        }
        val panel = BlockerPanel(context) {}
        panel.button(R.string.tg_block_home).performClick()
        assertTrue(panel.descendants.filterIsInstance<TextView>().any {
            it.text == app.getString(R.string.tg_block_fallback)
        })
    }

    private fun View.picture() = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { draw(Canvas(it)) }

    private fun BlockerPanel.laidOut(width: Int, height: Int) = apply {
        measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        layout(0, 0, width, height)
    }

    /** From Android 12 on, a ripple shows nothing in a window that is drawn without the render thread. */
    @Test @Config(sdk = [29, 34], qualifiers = "w320dp-h900dp-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun everyButtonShowsThatItIsPressed() {
        val panel = BlockerPanel(app)
        panel.showReason(BlockReason("example.news", false, listOf(BlockReason.Cause("Study")), gentle = true))
        panel.laidOut(320, 900)
        for (label in listOf(R.string.tg_block_home, R.string.tg_block_open, R.string.gentle_visit_begin)) {
            val button = panel.button(label)
            val before = button.picture()
            button.isPressed = true
            button.jumpDrawablesToCurrentState()
            assertFalse(app.getString(label), before.sameAs(button.picture()))
            button.isPressed = false
            button.jumpDrawablesToCurrentState()
            assertTrue(app.getString(label), before.sameAs(button.picture()))
        }
    }

    /** Nobody else cuts the picture to the corners of the panel. */
    @Test @Config(qualifiers = "w320dp-h900dp-xxxhdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun thePictureStaysInsideThePanelsRoundCorners() {
        val panel = BlockerPanel(app).laidOut(1280, 3600)
        val meadow = panel.descendants.filterIsInstance<BlockerMeadow>().single()
        meadow.visibility = View.VISIBLE
        val corner = android.graphics.Rect(0, 0, meadow.width, meadow.height)
        panel.offsetDescendantRectToMyCoords(meadow, corner)
        // A corner of 28 dp leaves 32.8 pixels free along the diagonal, one of 26 dp only 30.5.
        val picture = panel.picture()
        assertEquals(GrassPalette.Night.toArgb(), picture.getPixel(corner.left + 31, corner.bottom - 1 - 31))
        assertNotEquals(GrassPalette.Night.toArgb(), picture.getPixel(corner.left + 35, corner.bottom - 1 - 35))
    }

    /** Drawing it takes long, and the next cover needs the same thread. */
    @Test fun thePictureWaitsForAQuietThreadAndTheWordsDoNot() {
        val main = shadowOf(Looper.getMainLooper())
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            fun shown() = BlockerPanel(app).also(controller.get()::setContentView)
            fun BlockerPanel.meadow() = descendants.filterIsInstance<BlockerMeadow>().single()
            fun BlockerPanel.words() = descendants.filter { it is TextView && it.isShown }
                .map { Rect(0, 0, it.width, it.height).apply { offsetDescendantRectToMyCoords(it, this) } }.toList()
            fun waits() = ReflectionHelpers.getField<List<*>>(Looper.myQueue(), "mIdleHandlers").isNotEmpty()
            val panel = shown()
            fun somethingComes() {
                Handler(Looper.getMainLooper()).post {}
                main.idle()
            }
            main.idleFor(Duration.ofMillis(20))
            val words = panel.words()
            assertTrue(words.size >= 4 && words.none { it.isEmpty })
            repeat(50) {
                somethingComes()
                main.idleFor(Duration.ofMillis(200))
                assertFalse("it never gets quiet", panel.meadow().isShown)
            }
            panel.calm = false
            assertFalse("nor does it move", panel.meadow().calm)
            somethingComes()
            main.idleFor(Duration.ofSeconds(1))
            assertFalse("another app is opening", panel.meadow().isShown)
            panel.calm = true
            somethingComes()
            main.idleFor(Duration.ofMillis(299))
            assertFalse(panel.meadow().isShown)
            main.idleFor(Duration.ofMillis(1))
            assertTrue(panel.meadow().isShown)
            main.idleFor(Duration.ofMillis(20))
            assertEquals("its place was free all along", words, panel.words())
            assertFalse("once is enough", waits())

            val short = shown()
            somethingComes()
            controller.get().setContentView(View(app))
            main.idleFor(Duration.ofSeconds(1))
            assertEquals(View.INVISIBLE, short.meadow().visibility)
            assertFalse("a panel that has gone leaves nothing behind", waits())
        }
    }

    @Test @Config(qualifiers = "w320dp-h400dp-mdpi")
    fun shortDisplayKeepsBothButtonsInsideScrollableContent() {
        val panel = BlockerPanel(app) {}
        fun exact(value: Int) = View.MeasureSpec.makeMeasureSpec(value, View.MeasureSpec.EXACTLY)
        panel.measure(exact(320), exact(400))
        panel.layout(0, 0, 320, 400)
        val scroll = panel.descendants.filterIsInstance<ScrollView>().single()
        assertTrue(scroll.canScrollVertically(1))
        for (label in listOf(R.string.tg_block_home, R.string.tg_block_open)) {
            val button = scroll.button(label)
            assertTrue(button.height >= 48)
            assertTrue(button.width in 240..280)
        }
    }
}
