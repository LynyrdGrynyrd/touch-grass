package com.andebugulin.nfcguard

import android.app.UiAutomation
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.andebugulin.nfcguard.service.OverlayEnforcer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Observe the actual application overlay. OverlayEnforcer catches addView
 * failures, so returning normally from block() alone cannot prove the user
 * saw a window. Query from the instrumentation thread so the UI can draw.
 */
class OverlayEnforcerInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val automation = Configurator.getInstance()
    private val previousFlags = automation.uiAutomationFlags
    private val device by lazy { UiDevice.getInstance(instrumentation) }
    private val openApp = By.pkg(context.packageName).text(context.getString(R.string.tg_block_open))
    private val enforcer = OverlayEnforcer(context) { }

    @Before fun setUp() {
        // UI Automator otherwise disconnects accessibility services, including
        // the Touch Grass detector exercised elsewhere in the same suite.
        automation.setUiAutomationFlags(previousFlags or UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    }

    private fun show() {
        runBlocking(Dispatchers.Main) { enforcer.block("com.example.blocked") }
        assertTrue(
            "Overlay did not appear. Check Display over other apps.",
            device.wait(Until.hasObject(openApp), 5_000)
        )
    }

    private fun assertHidden() {
        assertTrue("The overlay is still visible", device.wait(Until.gone(openApp), 5_000))
    }

    @After fun tearDown() {
        try {
            instrumentation.runOnMainSync { enforcer.onDestroy() }
        } finally {
            automation.setUiAutomationFlags(previousFlags)
        }
    }

    @Test fun showingAndHidingTheOverlay() {
        show()
        runBlocking(Dispatchers.Main) { enforcer.onAllowed("com.example.allowed", isLauncher = false) }
        assertHidden()
    }

    @Test fun blockingTwiceIsIdempotent() {
        show()
        show()
        assertEquals("Only one overlay may be attached", 1, device.findObjects(openApp).size)
        instrumentation.runOnMainSync { enforcer.forceHideImmediate() }
        assertHidden()
    }

    @Test fun forceHideImmediateIsSafeWhenNothingIsShowing() {
        instrumentation.runOnMainSync { enforcer.forceHideImmediate() }
        assertHidden()
    }

    @Test fun onDestroyAfterBlockRemovesTheWindow() {
        show()
        instrumentation.runOnMainSync { enforcer.onDestroy() }
        assertHidden()
    }
}
