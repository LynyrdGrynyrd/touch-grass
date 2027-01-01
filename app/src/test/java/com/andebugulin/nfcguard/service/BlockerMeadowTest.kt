package com.andebugulin.nfcguard.service

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Path
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.FrameLayout
import com.andebugulin.nfcguard.ui.puck.MeadowPreferences
import java.time.Duration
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

    @Test fun theLockClosesOnceAndTheNextBreezeDoesNotReopenIt() {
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
            assertTrue(locked.sameAs(seal(415))) // Same instant in the second eight-second loop.
            meadow.newBlock()
            assertFalse(locked.sameAs(seal(8)))
            MeadowPreferences(controller.get()).setMotionEnabled(false)
            assertTrue(locked.sameAs(seal(4)))
        }
    }

    /** A cover can stay up for as long as the blocked app is open. */
    @Test fun theBreezeComesToRest() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val main = shadowOf(Looper.getMainLooper())
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val host = FrameLayout(controller.get())
            controller.get().setContentView(host)
            fun panel() = BlockerPanel(controller.get()).also {
                host.removeAllViews()
                host.addView(it, 360, 640)
            }
            var panel = panel()
            val reason = BlockReason("example.social", false, listOf(BlockReason.Cause("Study")))
            /** How many frames are drawn in this time, with a check every second. */
            fun frames(seconds: Int): Int {
                var drawn = 0
                repeat(seconds) {
                    panel.showReason(reason)
                    val end = SystemClock.uptimeMillis() + 1_000
                    while (SystemClock.uptimeMillis() < end) {
                        main.idleFor(Duration.ofMillis(16))
                        if (panel.isDirty) {
                            drawn++
                            panel.draw(Canvas(Bitmap.createBitmap(360, 640, Bitmap.Config.ARGB_8888)))
                        }
                    }
                }
                return drawn
            }
            assertTrue(frames(30) > 30 * 27)
            frames(5)
            assertTrue("only the scroll bar fades once", frames(60) < 30)
            host.visibility = View.INVISIBLE
            frames(1)
            host.visibility = View.VISIBLE
            assertTrue("it does not start again when the screen comes back on", frames(5) < 30)
            panel = panel()
            assertTrue("the next one moves", frames(5) > 5 * 20)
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
                assertTrue("still moves", drawn > 1)
                return drawn * (wait + draw) / (SystemClock.uptimeMillis() - start).toFloat()
            }
            val closing = busy(30, 10, 1_000)
            assertTrue("the lock closes smoothly enough: $closing", closing in .3f.. .55f)
            main.idleFor(Duration.ofMillis(500))
            val breeze = busy(30, 10, 6_000)
            assertTrue("the breeze takes $breeze", breeze <= .26f)
            while (!meadow.isDirty) main.idleFor(Duration.ofMillis(16))
            meadow.draw(slow(40))
            val locked = bitmap.lock()
            meadow.newBlock()
            meadow.draw(slow(0))
            assertFalse("a new block never waits", locked.sameAs(bitmap.lock()))
            val quick = busy(1, 1, 2_000)
            assertTrue("a fast phone keeps every frame: $quick", quick in .05f.. .08f)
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
            assertTrue("one slow frame is an accident", smooth.frames(1) { 2 } > 20)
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
            assertFalse(frame().sameAs(frame()))
            val preferences = MeadowPreferences(activity)
            preferences.setMotionEnabled(false)
            assertTrue(frame().sameAs(frame()))
            preferences.setMotionEnabled(true)
            assertFalse(frame().sameAs(frame()))
            host.removeView(meadow)
            assertTrue(frame().sameAs(frame()))
            preferences.setMotionEnabled(false)
            host.addView(meadow)
            assertTrue(frame().sameAs(frame()))
        }
    }
}
