package com.andebugulin.nfcguard.ui.puck

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rUS-w360dp-h640dp-mdpi")
class MeadowMotionTest {
    @get:Rule val compose = createComposeRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val powerChange = Intent(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
    private lateinit var view: View

    private fun show(playOnEntry: Boolean = false) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            view = LocalView.current
            PuckLandscape(false, 5, MeadowSeason.SPRING, playOnEntry = playOnEntry)
        }
        compose.mainClock.advanceTimeBy(64)
    }

    private fun frame(after: Long): Bitmap {
        compose.mainClock.advanceTimeBy(after)
        return compose.runOnIdle {
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also {
                view.draw(Canvas(it))
            }
        }
    }

    @Test fun theBreezeRepeatsWithoutReplayingTheRippleOrHop() {
        show(playOnEntry = true)
        val first = frame(576)
        val second = frame(BREEZE_MILLIS.toLong())
        val third = frame(BREEZE_MILLIS.toLong())
        assertFalse(first.sameAs(second))
        assertTrue(second.sameAs(third))
    }

    @Test fun returningToAnExistingMeadowHasOnlyTheBreeze() {
        show()
        val first = frame(576)
        assertTrue(first.sameAs(frame(BREEZE_MILLIS.toLong())))
        assertFalse(first.sameAs(frame(512)))
    }

    @Test fun batterySaverAndSystemAnimationChangesTakeEffectOnTheOpenScreen() {
        val power = shadowOf(app.getSystemService(PowerManager::class.java))
        fun batterySaver(enabled: Boolean) {
            compose.runOnIdle {
                power.setIsPowerSaveMode(enabled)
                app.sendBroadcast(powerChange)
            }
            compose.waitForIdle()
        }
        fun scale(value: Float) {
            compose.runOnIdle {
                Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, value)
            }
            compose.waitForIdle()
        }
        show(playOnEntry = true)
        assertFalse(frame(320).sameAs(frame(320)))
        batterySaver(true)
        val still = frame(128)
        assertTrue(still.sameAs(frame(512)))
        scale(0f)
        batterySaver(false)
        assertTrue(still.sameAs(frame(512)))
        scale(1f)
        assertFalse(frame(320).sameAs(frame(320)))
        scale(0f)
        assertTrue(still.sameAs(frame(512)))
        scale(1f)
    }

    @Test fun scrollingOutOfViewDisposesTheMotionObserverUntilTheMeadowReturns() {
        val uri = Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE)
        fun observers() = shadowOf(app.contentResolver).getContentObservers(uri).size
        compose.setContent {
            Column(Modifier.height(200.dp).verticalScroll(rememberScrollState())) {
                Spacer(Modifier.height(1.dp).testTag("top"))
                PuckLandscape(true)
                Spacer(Modifier.height(600.dp))
                Spacer(Modifier.height(1.dp).testTag("bottom"))
            }
        }
        val visible = compose.runOnIdle { observers() }
        compose.onNodeWithTag("bottom").performScrollTo()
        compose.runOnIdle { assertEquals(visible - 1, observers()) }
        compose.onNodeWithTag("top").performScrollTo()
        compose.runOnIdle { assertEquals(visible, observers()) }
    }
}
