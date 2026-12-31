package com.andebugulin.nfcguard.service

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import android.widget.TextView
import androidx.core.view.descendants
import androidx.test.core.app.ApplicationProvider
import java.time.Duration
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-rUS-w360dp-h640dp-mdpi")
class BlockFeedbackTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val main = shadowOf(Looper.getMainLooper())
    private var reject = false
    private var shown: BlockSplashCard? = null
    private lateinit var layout: WindowManager.LayoutParams
    private val windows = object : WindowManager by app.getSystemService(WindowManager::class.java) {
        override fun addView(view: View, params: ViewGroup.LayoutParams) {
            if (reject) throw WindowManager.BadTokenException()
            assertNull("Cards must never stack", shown)
            shown = view as BlockSplashCard
            layout = params as WindowManager.LayoutParams
        }

        override fun removeViewImmediate(view: View) {
            assertSame(shown, view)
            shown = null
        }
    }
    private val host = BlockSplash(app) { windows }
    private val feedback = BlockFeedback(app) { host }

    @Before fun reset() = ShadowToast.reset()
    @After fun close() = feedback.clear()

    private fun show(gentle: Boolean = false) {
        feedback.show(gentle) { true }
        main.idle()
    }

    private fun lines() = requireNotNull(shown).descendants.filterIsInstance<TextView>().map { it.text }.toList()

    @Test fun aSinglePassiveCardExpiresEvenWithoutAnotherForegroundEvent() {
        show()
        assertEquals(listOf("App blocked", "Open Touch Grass to see why."), lines())
        assertEquals(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, layout.type)
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        assertEquals(flags, layout.flags and flags)
        assertEquals(0, layout.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        assertTrue(shown!!.descendants.any { it is BlockerMeadow })
        assertFalse(shown!!.descendants.any { it.isClickable })
        assertEquals(0, ShadowToast.shownToastCount())
        main.idleFor(Duration.ofMillis(2700))
        assertNotNull(shown)
        main.idleFor(Duration.ofMillis(100))
        assertNull(shown)
    }

    @Test fun aNewBlockReplacesThePreviousCardAndResetsItsDeadline() {
        show()
        main.idleFor(Duration.ofSeconds(2))
        show(gentle = true)
        main.idleFor(Duration.ofSeconds(1))
        assertEquals(listOf("App paused", "Open Touch Grass for a short visit."), lines())
        host.dismiss() // Accessibility disconnected.
        assertNull(shown)
        main.idleFor(Duration.ofSeconds(3))
        assertNull(shown)
    }

    /** Someone who reopens a blocked app at once needs the next cover, not another copy of the same card. */
    @Test fun theSameBlockKeepsTheCardThatIsUpAndRestartsItsTimers() {
        show()
        val first = requireNotNull(shown)
        main.idleFor(Duration.ofMillis(2700))
        first.alpha = .4f // Halfway through fading out.
        first.translationY = -3f
        show()
        assertSame(first, shown)
        assertEquals(1f, first.alpha)
        assertEquals(0f, first.translationY)
        main.idleFor(Duration.ofMillis(2700))
        assertSame(first, shown)
        main.idleFor(Duration.ofMillis(100))
        assertNull(shown)
        show()
        assertNotSame("One that is gone is not brought back", first, shown)
    }

    @Test fun cancellationDropsQueuedAndVisibleCardsAndInvalidResultsNeverFallBackToAToast() {
        feedback.show(false) { true }
        feedback.clear()
        main.idle()
        assertNull(shown)
        feedback.show(false) { false }
        main.idle()
        assertNull(shown)
        show()
        feedback.clear()
        assertNull(shown)
        assertEquals(0, ShadowToast.shownToastCount())
    }

    @Test fun aRejectedWindowGivesOneTextFallbackAndAllowsTheNextCard() {
        reject = true
        show(true)
        assertNull(shown)
        assertEquals(1, ShadowToast.shownToastCount())
        assertTrue(ShadowToast.getTextOfLatestToast().contains("Open Touch Grass for a short visit."))
        reject = false
        show()
        assertNotNull(shown)
        assertEquals(1, ShadowToast.shownToastCount())
    }

    @Test @Config(qualifiers = "es-rES-w320dp-h480dp-mdpi", fontScale = 2f)
    fun aSmallScreenKeepsTheLargerTranslatedTextAboveTheArt() {
        show()
        val card = requireNotNull(shown)
        card.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(440, View.MeasureSpec.AT_MOST))
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        assertEquals("Aplicación bloqueada", lines().first())
        assertTrue(card.width <= 288)
        val art = card.descendants.filterIsInstance<BlockerMeadow>().single()
        for (text in card.descendants.filterIsInstance<TextView>()) {
            assertTrue(text.bottom <= art.top)
            assertEquals(text.text.length, text.layout.getLineEnd(text.lineCount - 1))
        }
        assertTrue(art.height > 0)
    }

    @Test @Config(sdk = [34])
    fun theCardRespectsAndroidsExtendedReadingTime() {
        shadowOf(app.getSystemService(AccessibilityManager::class.java)).setNonInteractiveUiTimeout(6000)
        show()
        main.idleFor(Duration.ofSeconds(4))
        assertNotNull(shown)
        main.idleFor(Duration.ofSeconds(2))
        assertNull(shown)
    }
}
