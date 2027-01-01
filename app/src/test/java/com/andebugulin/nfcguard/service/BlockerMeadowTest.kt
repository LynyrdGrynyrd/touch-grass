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

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h640dp-mdpi")
class BlockerMeadowTest {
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
                // Inside the medallion, independent of the swaying landscape.
                return Bitmap.createBitmap(bitmap, 166, 52, 28, 43)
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
            /** The share of the time that went into drawing. */
            fun busy(canvas: Canvas, draw: Long, until: Long): Float {
                val start = SystemClock.uptimeMillis()
                var drawn = 0
                while (SystemClock.uptimeMillis() - start < until) {
                    main.idleFor(Duration.ofMillis(16))
                    if (meadow.isDirty) {
                        meadow.draw(canvas)
                        drawn++
                    }
                }
                assertTrue("still moves", drawn > 1)
                return drawn * draw / (SystemClock.uptimeMillis() - start).toFloat()
            }
            val closing = busy(slow(40), 40, 1_000)
            assertTrue("the lock closes smoothly enough: $closing", closing in .3f.. .55f)
            main.idleFor(Duration.ofMillis(500))
            val breeze = busy(slow(40), 40, 6_000)
            assertTrue("the breeze takes $breeze", breeze <= .26f)
            val stuck = busy(slow(300), 300, 6_000)
            assertTrue("the breeze takes $stuck", stuck <= .26f)
            meadow.draw(slow(300))
            val locked = bitmap.copy(Bitmap.Config.ARGB_8888, false)
            meadow.newBlock()
            meadow.draw(slow(0))
            assertFalse("a new block never waits", locked.sameAs(bitmap))
            val quick = busy(slow(2), 2, 2_000)
            assertTrue("a fast phone keeps every frame: $quick", quick in .05f.. .08f)
        }
    }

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
