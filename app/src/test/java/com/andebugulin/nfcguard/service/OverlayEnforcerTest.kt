package com.andebugulin.nfcguard.service

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.test.core.app.ApplicationProvider
import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.BlockDecider
import com.andebugulin.nfcguard.Mode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class OverlayEnforcerTest {
    @Test fun rejectedWindowIsRetriedAndExistingPanelStillChecksScreen() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        var attempts = 0
        var unlocked = true
        val manager = object : WindowManager by requireNotNull(app.getSystemService(WindowManager::class.java)) {
            override fun addView(view: View, params: ViewGroup.LayoutParams) {
                if (++attempts == 1) throw WindowManager.BadTokenException()
            }
            override fun removeViewImmediate(view: View) = Unit
        }
        val context = object : ContextWrapper(app) {
            override fun getSystemService(name: String): Any? =
                if (name == Context.WINDOW_SERVICE) manager else super.getSystemService(name)
        }
        val enforcer = OverlayEnforcer(context, canShow = { unlocked }) {}
        val mode = Mode("study", "Study", listOf("example.news"))
        val state = AppState(modes = listOf(mode), activeModes = setOf(mode.id))
        val rule = BlockerService.Enforcement(state.activeModes, BlockDecider.ruleFor(state))
        fun applyBlock() = runBlocking { enforcer.block("example.news", state, rule) }

        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            assertFalse(applyBlock())
            assertTrue(applyBlock())
            assertTrue(applyBlock())
            assertEquals(2, attempts)
            unlocked = false
            assertFalse(applyBlock())
            enforcer.forceHideImmediate()
            assertFalse(applyBlock())
            assertEquals(2, attempts)
        } finally {
            enforcer.onDestroy()
            Dispatchers.resetMain()
        }
    }

    /** Our own screen can take seconds to start, and an overlay left up meanwhile hides an allowed app. */
    @Test fun theOverlayGoesAtOnceEvenIfTheMainThreadIsBusyNext() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val real = requireNotNull(app.getSystemService(WindowManager::class.java))
        var shown: View? = null
        val manager = object : WindowManager by real {
            override fun addView(view: View, params: ViewGroup.LayoutParams) {
                real.addView(view, params)
                shown = view
            }
        }
        val context = object : ContextWrapper(app) {
            override fun getSystemService(name: String): Any? =
                if (name == Context.WINDOW_SERVICE) manager else super.getSystemService(name)
        }
        val enforcer = OverlayEnforcer(context) {}

        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            for (hide in listOf({ runBlocking { enforcer.onAllowed() } }, enforcer::onDestroy)) {
                assertTrue(runBlocking { enforcer.block("example.news") })
                shadowOf(Looper.getMainLooper()).idle()
                assertTrue(requireNotNull(shown).isAttachedToWindow)
                hide()
                assertFalse(requireNotNull(shown).isAttachedToWindow)
            }
        } finally {
            Dispatchers.resetMain()
        }
    }
}
