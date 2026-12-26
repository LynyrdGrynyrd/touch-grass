package com.andebugulin.nfcguard.widget

import android.app.Application
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.data.AppStateRepository
import com.andebugulin.nfcguard.data.StatsRepository
import com.andebugulin.nfcguard.testing.mode
import com.andebugulin.nfcguard.testing.resetAppStateRepository
import com.andebugulin.nfcguard.ui.MainActivity
import com.andebugulin.nfcguard.ui.puck.expectedRules
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MeadowWidgetTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val manager get() = AppWidgetManager.getInstance(app)
    private fun render(status: MeadowStatus, sessions: Int) =
        meadowViews(app, status, sessions).apply(app, FrameLayout(app))

    @Before fun prepare() {
        resetAppStateRepository()
    }

    @After fun remove() {
        MeadowWidget().onDisabled(app)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun onlyAConfirmedSessionGetsDaylightAndAConfirmedStopGetsNight() {
        val active = AppState(modes = listOf(mode()), activeModes = setOf("m1"))
        val confirmed = active.expectedRules()
        val stale = active.copy(modes = listOf(mode(apps = listOf("another.app")))).expectedRules()
        assertEquals(MeadowStatus.ON, meadowStatus(active, confirmed, idle = false, permissions = true))
        assertEquals(MeadowStatus.ACCESS, meadowStatus(active, confirmed, idle = false, permissions = false))
        assertEquals(MeadowStatus.CHECK, meadowStatus(active, null, idle = false, permissions = true))
        assertEquals(MeadowStatus.CHECK, meadowStatus(active, stale, idle = false, permissions = true))
        assertEquals(MeadowStatus.CHECK, meadowStatus(AppState(), confirmed, idle = false, permissions = true))
        assertEquals(MeadowStatus.CHECK, meadowStatus(AppState(), null, idle = false, permissions = true))
        assertEquals(MeadowStatus.OFF, meadowStatus(AppState(), null, idle = true, permissions = true))
    }

    @Test fun artworkShowsEachCompletionWithoutExceedingTheLiveMeadow() {
        fun art(status: MeadowStatus, count: Int): Bitmap {
            val view = render(status, count).findViewById<ImageView>(R.id.meadow_art)
            return (view.drawable as BitmapDrawable).bitmap
        }
        val day = art(MeadowStatus.ON, 3)
        assertTrue(day.byteCount < 256 * 1024)
        assertFalse(day.sameAs(art(MeadowStatus.OFF, 3)))
        assertFalse(day.sameAs(art(MeadowStatus.ON, 4)))
        assertFalse(art(MeadowStatus.OFF, 12).sameAs(art(MeadowStatus.OFF, 134)))
        assertTrue(art(MeadowStatus.OFF, 100).sameAs(art(MeadowStatus.OFF, 134)))
        assertTrue(render(MeadowStatus.OFF, 365).contentDescription.contains("Northern lights"))
        assertTrue(render(MeadowStatus.ON, 365).contentDescription.contains("A rainbow"))
        val count = render(MeadowStatus.ON, 134).findViewById<TextView>(R.id.meadow_count)
        assertEquals("12 flowers", count.text.toString())
    }

    @Test fun launcherTracksDiscoveriesWithoutRefreshingForEverySession() {
        val id = shadowOf(manager).createWidgets(MeadowWidget::class.java, R.layout.meadow_widget, 1).first()
        val log = StatsRepository.getInstance(app)
        fun advance(times: Int): View {
            repeat(times) { log.recordPuckCompletion() }
            shadowOf(Looper.getMainLooper()).idle()
            return shadowOf(manager).getViewFor(id)
        }
        val first = advance(13)
        assertTrue(first.contentDescription.contains("Spotted mushrooms"))
        val image = first.findViewById<ImageView>(R.id.meadow_art).drawable
        assertSame(image, advance(11).findViewById<ImageView>(R.id.meadow_art).drawable)
        assertTrue(advance(1).contentDescription.contains("A winding creek"))
    }

    @Test fun oneAccessibleTapTargetOpensTheAppWithoutChangingFocus() {
        val view = render(MeadowStatus.ON, 1)
        assertTrue(view.hasOnClickListeners())
        assertEquals("Focus on. 1 flower in your meadow. Open Touch Grass.", view.contentDescription.toString())
        val open = PendingIntent.getActivity(app, R.id.meadow_widget, Intent(app, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE)
        assertTrue(shadowOf(requireNotNull(open)).isActivity)
    }

    @Test fun updatesOnlyTheMeadowOnCompletionAndDetachesAfterRemovingTheLastWidget() {
        val ids = shadowOf(manager).createWidgets(MeadowWidget::class.java, R.layout.meadow_widget, 2)
        val log = StatsRepository.getInstance(app)
        fun count(id: Int) = shadowOf(manager).getViewFor(id).findViewById<TextView>(R.id.meadow_count).text.toString()
        assertEquals("0 flowers", count(ids.first()))
        log.recordPuckCompletion()
        shadowOf(Looper.getMainLooper()).idle()
        for (id in ids) assertEquals("1 flower", count(id))

        fun firstScene() = shadowOf(manager).getViewFor(ids.first()).findViewById<ImageView>(R.id.meadow_art).drawable
        val before = firstScene()
        log.recordBlockedAttempt("unrelated.app")
        shadowOf(Looper.getMainLooper()).idle()
        assertSame("An unrelated stat must not redraw the meadow", before, firstScene())

        runBlocking {
            AppStateRepository.getInstance(app).update {
                it.copy(modes = listOf(mode(name = "Private name")), activeModes = setOf("m1"))
            }
        }
        shadowOf(Looper.getMainLooper()).idle()
        val widget = shadowOf(manager).getViewFor(ids.first())
        assertFalse(widget.contentDescription.toString().contains("Private name"))
        assertEquals("Set up", widget.findViewById<TextView>(R.id.meadow_status).text.toString())
        MeadowWidget().onDisabled(app)
        log.recordPuckCompletion()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("1 flower", count(ids.first()))
    }

    @Test @Config(sdk = [26, 34])
    fun bothLabelsFitASingleRowOnACompactAndAWideLauncher() {
        val density = app.resources.displayMetrics.density
        fun exact(dp: Int) = View.MeasureSpec.makeMeasureSpec((dp * density).toInt(), View.MeasureSpec.EXACTLY)
        for (status in MeadowStatus.entries) {
            for (width in listOf(128, 300)) {
                val widget = render(status, 12)
                widget.measure(exact(width), exact(48))
                widget.layout(0, 0, widget.measuredWidth, widget.measuredHeight)
                for (id in listOf(R.id.meadow_status, R.id.meadow_count)) {
                    val text = widget.findViewById<TextView>(id)
                    assertTrue(text.width >= 47 * density)
                    assertEquals(1, text.lineCount)
                    assertEquals("Ellipsized ${text.text} at ${width}dp", 0, text.layout.getEllipsisCount(0))
                }
            }
        }
    }
}
