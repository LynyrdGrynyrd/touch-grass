package com.andebugulin.nfcguard.service

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.descendants
import androidx.test.core.app.ApplicationProvider
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.ui.MainActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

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
