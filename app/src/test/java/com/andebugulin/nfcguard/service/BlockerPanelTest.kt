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

    @Test fun changingTheReasonReplacesOldDetailsWithoutDismissingTheBlocker() {
        val panel = BlockerPanel(app)
        fun labels() = panel.descendants.filterIsInstance<TextView>()
            .filter { it.visibility == View.VISIBLE }.joinToString { it.text }
        val reason = BlockReason("example.hidden", false, listOf(BlockReason.Cause("Study", puck = "Desk")))
        panel.showReason(reason)
        assertTrue(labels().contains("Study · Tap Desk to end"))
        assertFalse(labels().contains("example.hidden"))
        panel.showReason(reason.copy(allowList = true, causes = listOf(BlockReason.Cause("Family"))))
        assertTrue(labels().contains("Family · Until unlocked"))
        assertTrue(labels().contains(app.getString(R.string.block_not_allowed)))
        assertFalse(labels().contains("Study"))
        panel.showReason(null)
        assertFalse(labels().contains("Family"))
        assertTrue(labels().contains(app.getString(R.string.tg_block_instructions)))
        assertEquals(View.VISIBLE, panel.visibility)
    }

    @Test fun aPersonalReminderAndPauseLeaveTheScreenWhenTheRuleChanges() {
        val panel = BlockerPanel(app)
        val reason = BlockReason("example.news", false, listOf(BlockReason.Cause("Study")),
            intentions = listOf("One chapter at a time"), gentle = true)
        panel.showReason(reason)
        val option = panel.descendants.filterIsInstance<GentlePauseView>().single()
        val note = panel.descendants.filterIsInstance<TextView>().single { it.text.contains("One chapter") }
        assertEquals(View.VISIBLE, note.visibility)
        assertEquals(View.VISIBLE, option.visibility)
        // This panel isn't backed by a service. It should explain the failure.
        panel.button(R.string.gentle_visit_begin).performClick()
        assertTrue(option.descendants.filterIsInstance<TextView>().any {
            it.text == app.getString(R.string.gentle_visit_failed)
        })
        panel.showReason(reason.copy(intentions = emptyList(), gentle = false))
        assertEquals(View.GONE, option.visibility)
        assertEquals(View.GONE, note.visibility)
        assertTrue(note.text.isEmpty())
    }

    @Test fun knownAppsUseFriendlyNamesAndExpiredTimersNeverPredictAnUnlock() {
        val pkg = "example.social"
        shadowOf(app.packageManager).installPackage(android.content.pm.PackageInfo().apply {
            packageName = pkg
            applicationInfo = android.content.pm.ApplicationInfo().apply {
                packageName = pkg
                nonLocalizedLabel = "Social"
            }
        })
        val reason = BlockReason(pkg, false, listOf(BlockReason.Cause("Study", endsAt = 1000L)))
        assertEquals("Social is blocked", reason.title(app))
        assertEquals("Study · Still active", reason.details(app, now = 1000L))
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
