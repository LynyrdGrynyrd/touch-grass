package com.andebugulin.nfcguard.service

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.FrameLayout
import android.widget.ScrollView
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.view.descendants
import com.andebugulin.nfcguard.ui.puck.MeadowPreferences
import com.andebugulin.nfcguard.ui.puck.drawMeadowFrame
import com.andebugulin.nfcguard.ui.puck.meadowGrowth
import com.andebugulin.nfcguard.ui.puck.meadowSeason
import java.time.Duration
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h640dp-mdpi")
class BlockerMeadowTest {
    @After fun forgetThatItWasSlow() = ReflectionHelpers.setStaticField(BlockerMeadow::class.java, "stillUntil", 0L)

    @Test fun theLockClosesOnceForEachBlock() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val host = FrameLayout(controller.get())
            val meadow = BlockerMeadow(controller.get())
            host.addView(meadow, 360, 164)
            controller.get().setContentView(host)
            fun seal(frames: Int): Bitmap {
                repeat(frames) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
                val bitmap = Bitmap.createBitmap(360, 164, Bitmap.Config.ARGB_8888)
                meadow.draw(Canvas(bitmap))
                return bitmap.lock()
            }
            val arriving = seal(8)
            val locked = seal(85)
            assertFalse(arriving.sameAs(locked))
            assertTrue(locked.sameAs(seal(415)))
            val calm = Bitmap.createBitmap(360, 164, Bitmap.Config.ARGB_8888)
            CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, androidx.compose.ui.graphics.Canvas(Canvas(calm)), Size(360f, 164f)) {
                drawMeadowFrame(controller.get().meadowSeason(), 1f, meadowGrowth(0), 0f)
            }
            val ended = Bitmap.createBitmap(360, 164, Bitmap.Config.ARGB_8888).also { meadow.draw(Canvas(it)) }
            // Beside the lock. The view cuts its corners, which rounds a few colors differently.
            fun Bitmap.greens() = (30..120).flatMap { x -> (30..140).map { y -> Color.green(getPixel(x, y)) } }
            val off = calm.greens().zip(ended.greens()).maxOf { (one, other) -> abs(one - other) }
            assertTrue("the breeze ends where the wind is still, $off", off < 8)
            meadow.newBlock()
            val closing = seal(8)
            assertFalse(locked.sameAs(closing))
            seal(20)
            meadow.newBlock()
            assertTrue("it starts anew", closing.sameAs(seal(8)))
            assertTrue(locked.sameAs(seal(85)))
            meadow.newBlock()
            assertFalse(locked.sameAs(seal(8)))

            val stopped = seal(12)
            assertFalse(locked.sameAs(stopped))
            meadow.calm = false
            assertFalse("not even a last frame", meadow.isDirty)
            assertTrue("another app is opening and needs the time", stopped.sameAs(seal(85)))
            assertFalse(meadow.isDirty)
            meadow.calm = true
            assertTrue("it has closed meanwhile", locked.sameAs(seal(1)))

            meadow.newBlock()
            seal(8)
            MeadowPreferences(controller.get()).setMotionEnabled(false)
            assertTrue(locked.sameAs(seal(4)))
        }
    }

    /** A cover can stay up for as long as the blocked app is open. */
    @Test fun thePictureRestsOnceTheLockHasClosed() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val main = shadowOf(Looper.getMainLooper())
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val host = FrameLayout(controller.get())
            controller.get().setContentView(host)
            val reason = BlockReason("example.social", false, listOf(BlockReason.Cause("Study")))
            /** The picture comes once nothing else has needed the main thread for a while. */
            fun panel() = BlockerPanel(controller.get()).also {
                host.removeAllViews()
                host.addView(it, 360, 640)
                it.showReason(reason)
                // Its fade starts from a time that another test can leave behind.
                it.descendants.filterIsInstance<ScrollView>().single().isVerticalScrollBarEnabled = false
                val meadow = it.descendants.filterIsInstance<BlockerMeadow>().single()
                repeat(40) { if (!meadow.isShown) main.idleFor(Duration.ofMillis(16)) }
            }
            var panel = panel()
            /** How many frames are drawn in this time, with a check every second. */
            val picture = Bitmap.createBitmap(360, 640, Bitmap.Config.ARGB_8888)
            fun frames(seconds: Int): Int {
                var drawn = 0
                repeat(seconds) {
                    panel.showReason(reason)
                    val end = SystemClock.uptimeMillis() + 1_000
                    while (SystemClock.uptimeMillis() < end) {
                        main.idleFor(Duration.ofMillis(16))
                        if (panel.isDirty) {
                            drawn++
                            panel.draw(Canvas(picture))
                        }
                    }
                }
                return drawn
            }
            assertTrue(frames(1) in 27..31)
            frames(3)
            val closed = Bitmap.createBitmap(picture)
            assertEquals(0, frames(60))
            host.visibility = View.INVISIBLE
            frames(1)
            host.visibility = View.VISIBLE
            frames(1)
            assertTrue("it does not start again when the screen comes back on", closed.sameAs(picture))
            panel = panel()
            assertTrue("the next one moves", frames(1) > 20)
            MeadowPreferences(controller.get()).setMotionEnabled(false)
            frames(1)
            assertTrue("it has stopped where a still one is", closed.sameAs(picture))
        }
    }

    /** The next cover needs the thread that draws this. It may not wait behind a picture that takes long. */
    @Test fun aSlowPhoneGetsFewerFramesInsteadOfABusyMainThread() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val main = shadowOf(Looper.getMainLooper())
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val host = FrameLayout(controller.get())
            val meadow = BlockerMeadow(controller.get())
            host.addView(meadow, 360, 164)
            controller.get().setContentView(host)
            main.idleFor(Duration.ofMillis(32))
            val bitmap = Bitmap.createBitmap(360, 164, Bitmap.Config.ARGB_8888)
            // Each picture takes this long.
            fun slow(millis: Long) = object : Canvas(bitmap) {
                override fun clipPath(path: Path): Boolean {
                    ShadowSystemClock.advanceBy(Duration.ofMillis(millis))
                    return super.clipPath(path)
                }
            }
            /** The share of the time that went into frames: first a wait for somewhere to draw, then the picture. */
            fun busy(wait: Long, draw: Long, until: Long): Float {
                val start = SystemClock.uptimeMillis()
                var drawn = 0
                while (SystemClock.uptimeMillis() - start < until) {
                    main.idleFor(Duration.ofMillis(16))
                    if (meadow.isDirty) {
                        ShadowSystemClock.advanceBy(Duration.ofMillis(wait))
                        meadow.draw(slow(draw))
                        drawn++
                    }
                }
                return drawn * (wait + draw) / (SystemClock.uptimeMillis() - start).toFloat()
            }
            val closing = busy(30, 10, 1_000)
            assertTrue("the lock closes smoothly enough: $closing", closing in .3f.. .55f)
            busy(30, 10, 500)
            val locked = bitmap.lock()
            meadow.newBlock()
            busy(0, 40, 200)
            meadow.newBlock()
            meadow.draw(slow(0))
            assertFalse("a new block never waits", locked.sameAs(bitmap.lock()))
            val quick = busy(1, 1, 1_000)
            assertTrue("a fast phone keeps every frame: $quick", quick in .05f.. .08f)
            val ends = listOf(25L, 30L, 35L, 40L, 45L).map { draw ->
                meadow.newBlock()
                busy(0, draw, 1_500)
                Bitmap.createBitmap(bitmap).beside()
            }
            MeadowPreferences(controller.get()).setMotionEnabled(false)
            meadow.draw(slow(0))
            for (end in ends) assertTrue("the last frame is never left out", end.sameAs(bitmap.beside()))
        }
    }

    /** Seen after a restart: one frame took up to 300 ms, and the next block waited behind it. */
    @Test fun aPhoneThatIsTooSlowGetsAStillPicture() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val main = shadowOf(Looper.getMainLooper())
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val host = FrameLayout(controller.get())
            controller.get().setContentView(host)
            fun meadow() = BlockerMeadow(controller.get()).also {
                host.removeAllViews()
                host.addView(it, 360, 164)
                main.idleFor(Duration.ofMillis(16))
                it.draw(Canvas(Bitmap.createBitmap(360, 164, Bitmap.Config.ARGB_8888)))
            }
            fun BlockerMeadow.picture() = Bitmap.createBitmap(360, 164, Bitmap.Config.ARGB_8888).also { draw(Canvas(it)) }
            /** How many frames are drawn in this time. */
            fun BlockerMeadow.frames(seconds: Int, wait: (Int) -> Long): Int {
                var drawn = 0
                repeat(seconds * 60) {
                    main.idleFor(Duration.ofMillis(16))
                    if (isDirty) {
                        ShadowSystemClock.advanceBy(Duration.ofMillis(wait(drawn++)))
                        picture()
                    }
                }
                return drawn
            }
            val smooth = meadow()
            smooth.frames(3) { if (it % 5 == 2) 200 else 2 }
            assertFalse("one slow frame is an accident", smooth.still)
            val closed = smooth.picture().lock()

            val slow = meadow()
            val drawn = slow.frames(3) { 60 }
            assertTrue("$drawn", drawn in 3..4)
            assertTrue("finished, with the lock closed", slow.picture().lock().sameAs(closed))
            val still = slow.picture()
            slow.newBlock()
            assertEquals(0, slow.frames(3) { 60 })
            assertTrue(slow.picture().sameAs(still))

            val next = meadow()
            assertTrue("the next one is finished at once", next.picture().sameAs(still))
            assertEquals(0, next.frames(1) { 60 })
            ShadowSystemClock.advanceBy(Duration.ofMinutes(1))
            assertEquals("for as long as it is up", 0, next.frames(1) { 60 })
            val later = meadow()
            assertTrue("and later it gets another chance", later.frames(1) { 2 } > 20)
            later.newBlock()
            later.frames(1) { 60 }
            assertTrue("it stops with the lock closed here too", later.picture().lock().sameAs(closed))
        }
    }

    /** The leaves and the light around the medallion, far from the corners, which get darker each time. */
    private fun Bitmap.beside() = Bitmap.createBitmap(this, 100, 10, 160, 130)

    /** The inside of the medallion, which the swaying landscape does not change. */
    private fun Bitmap.lock() = Bitmap.createBitmap(this, 166, 52, 28, 43)

    @Test fun theOverlayMovesOnlyWhileVisibleAndEnabled() {
        // Advance vsync with the test looper instead of draining the entire animation at once.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val host = FrameLayout(activity)
            activity.setContentView(host)
            val meadow = BlockerMeadow(activity)
            host.addView(meadow)
            fun frame(): Bitmap {
                repeat(20) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
                return Bitmap.createBitmap(meadow.width, meadow.height, Bitmap.Config.ARGB_8888).also {
                    meadow.draw(Canvas(it))
                }
            }
            assertFalse(frame().sameAs(frame()))
            host.visibility = View.INVISIBLE
            assertTrue(frame().sameAs(frame()))
            host.visibility = View.VISIBLE
            val seenAgain = frame()
            assertTrue("only a new block moves it again", seenAgain.sameAs(frame()))
            meadow.newBlock()
            assertFalse(frame().sameAs(frame()))
            val preferences = MeadowPreferences(activity)
            preferences.setMotionEnabled(false)
            val finished = frame()
            assertTrue(finished.sameAs(frame()))
            assertTrue("hidden halfway, it is finished too", finished.sameAs(seenAgain))
            preferences.setMotionEnabled(true)
            meadow.newBlock()
            assertFalse(frame().sameAs(frame()))
            host.removeView(meadow)
            assertTrue(frame().sameAs(frame()))
            preferences.setMotionEnabled(false)
            host.addView(meadow)
            assertTrue(frame().sameAs(frame()))
        }
    }
}
