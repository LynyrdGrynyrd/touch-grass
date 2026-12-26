package com.andebugulin.nfcguard.service

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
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
