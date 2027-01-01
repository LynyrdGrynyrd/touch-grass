package com.andebugulin.nfcguard.service

import android.app.ActivityManager
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
import com.andebugulin.nfcguard.testing.setDetectorState
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.shadows.ShadowToast

/**
 * When HOME is sent and when it is held back is pure bookkeeping over
 * `block`/`onAllowed`. Observing the launcher is not necessary: the HOME
 * *intent* is the observable, and with `ForegroundDetectorService.isRunning`
 * false the accessibility path is skipped, making the fallback deterministic.
 *
 * What stays device-only is whether accessibility's `goHome()` actually moves
 * the launcher on a given OEM build.
 */
@RunWith(RobolectricTestRunner::class)
class ForceCloseEnforcerTest {

    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private lateinit var enforcer: ForceCloseEnforcer

    private val blocked = "com.example.social"

    @Before fun setUp() {
        // No accessibility service in a JVM test, so forceClose takes the
        // documented Intent fallback rather than ForegroundDetectorService.
        setDetectorState("isRunning", false)
        enforcer = ForceCloseEnforcer(app)
        drainStartedActivities()
        ShadowToast.reset()
    }

    @After fun tearDown() {
        enforcer.onDestroy()
    }

    /** Each force-close sends one HOME intent; draining counts them. */
    private fun drainStartedActivities(): List<Intent> {
        val out = mutableListOf<Intent>()
        while (true) out += shadowOf(app).nextStartedActivity ?: break
        return out
    }

    private fun forceCloses(): List<Intent> {
        ShadowLooper.idleMainLooper()
        return drainStartedActivities()
    }

    private fun block(pkg: String) = runBlocking { enforcer.block(pkg) }
    private fun gone() = runBlocking { enforcer.onAllowed() }

    @Test @Config(sdk = [34])
    fun `Android 14 requests Home without trying to stop another package`() {
        assertTrue(block(blocked))
        assertEquals(1, forceCloses().size)
        assertEquals(null, shadowOf(app.getSystemService(ActivityManager::class.java)).backgroundPackage)
    }

    @Test fun `blocking an app sends the user HOME`() {
        block(blocked)

        val intents = forceCloses()
        assertEquals(1, intents.size)
        assertEquals(Intent.ACTION_MAIN, intents[0].action)
        assertTrue(intents[0].categories.contains(Intent.CATEGORY_HOME))
        assertTrue(
            "HOME from a non-Activity context needs NEW_TASK",
            intents[0].flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0
        )
    }

    @Test fun `failed HOME cannot confirm or show a success toast while it settles`() {
        var attempts = 0
        enforcer = ForceCloseEnforcer(object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) {
                if (++attempts == 1) throw ActivityNotFoundException()
                super.startActivity(intent)
            }
        })
        assertFalse(block(blocked))
        assertFalse(block(blocked))
        assertEquals(1, attempts)
        assertTrue(forceCloses().isEmpty())
        assertEquals(null, ShadowToast.getTextOfLatestToast())

        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        assertTrue("nothing was sent yet that could have closed anything", block(blocked))
        assertTrue(block(blocked))
        assertEquals(2, attempts)
        assertEquals(1, forceCloses().size)
    }

    @Test fun `only fresh HOME actions qualify for block feedback`() {
        assertEquals(ForceCloseEnforcer.HomeResult.SENT, enforcer.sendHome(blocked, stillInFront = true))
        assertEquals(ForceCloseEnforcer.HomeResult.ALREADY_SENT, enforcer.sendHome(blocked, stillInFront = true))
        assertEquals(ForceCloseEnforcer.HomeResult.SENT, enforcer.sendHome("com.example.other", stillInFront = false))
    }

    @Test fun `HOME is not repeated while the last one is still at work`() {
        block(blocked)
        assertEquals(1, forceCloses().size)
        assertEquals(1_000L, enforcer.settling())

        ShadowSystemClock.advanceBy(Duration.ofMillis(999))
        enforcer.sendHome(blocked, stillInFront = true)
        assertEquals(0, forceCloses().size)
        assertEquals(1, enforcer.tries)

        ShadowSystemClock.advanceBy(Duration.ofMillis(1))
        assertEquals(0L, enforcer.settling())
        enforcer.sendHome(blocked, stillInFront = true)
        assertEquals("the app is still there, so HOME did not work", 1, forceCloses().size)
        assertEquals(2, enforcer.tries)
    }

    /** It would close whatever has come to the front since. */
    @Test fun `HOME is not repeated without proof that the first one did not work`() {
        val audio = app.getSystemService(AudioManager::class.java)
        fun repeated(stillInFront: Boolean = true, meanwhile: () -> Unit = {}): Int {
            gone()
            block(blocked)
            meanwhile()
            ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
            enforcer.sendHome(blocked, stillInFront)
            return forceCloses().size - 1
        }
        assertEquals(1, repeated())
        assertEquals("its own next window", 1, repeated { enforcer.overtakenBy(blocked) })
        assertEquals(0, repeated(stillInFront = false))
        assertEquals("another app has opened a window", 0, repeated { enforcer.overtakenBy("com.android.phone") })
        assertEquals("a call came and went", 0, repeated { enforcer.overtakenBy(null) })
        for (mode in listOf(AudioManager.MODE_RINGTONE, AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION)) {
            assertEquals("audio mode $mode", 0, repeated { audio.mode = mode })
        }
        audio.mode = AudioManager.MODE_NORMAL
        assertEquals("only what came since the last time counts", 1, repeated())
    }

    @Test fun `a different app is closed immediately`() {
        block(blocked)
        assertEquals(1, forceCloses().size)

        block("com.example.other")
        assertEquals(1, forceCloses().size)
        assertEquals(1, enforcer.tries)
    }

    @Test fun `reopening an app that had gone is met with HOME at once`() {
        repeat(3) {
            block(blocked)
            assertEquals(1, forceCloses().size)
            assertEquals(1, enforcer.tries)
            gone()
        }
    }

    @Test fun `onAllowed before anything was blocked is a no-op`() {
        gone()
        assertEquals(0, forceCloses().size)
    }
}
