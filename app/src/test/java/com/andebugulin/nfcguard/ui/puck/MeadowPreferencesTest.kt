package com.andebugulin.nfcguard.ui.puck

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.Context
import android.graphics.drawable.BitmapDrawable
import android.os.Looper
import android.widget.ImageView
import androidx.test.core.app.ApplicationProvider
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.testing.resetAppStateRepository
import com.andebugulin.nfcguard.widget.MeadowWidget
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MeadowPreferencesTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    @After fun tearDown() {
        MeadowWidget().onDisabled(app)
        shadowOf(Looper.getMainLooper()).idle()
        resetAppStateRepository()
    }

    @Test fun calendarRefreshesOnResumeUntilASeasonIsPinned() {
        var current = MeadowSeason.WINTER
        val preferences = MeadowPreferences(app) { current }
        assertNull(preferences.season)
        assertEquals(current, preferences.effectiveSeason)
        current = MeadowSeason.SPRING
        preferences.refresh()
        assertEquals(current, preferences.effectiveSeason)

        preferences.selectSeason(MeadowSeason.AUTUMN)
        current = MeadowSeason.SUMMER
        preferences.refresh()
        assertEquals(MeadowSeason.AUTUMN, preferences.effectiveSeason)
        assertEquals(MeadowSeason.AUTUMN, app.meadowSeason())
        preferences.selectSeason(null)
        assertEquals(current, preferences.effectiveSeason)
        assertNull(MeadowPreferences(app).season)
        assertEquals(currentMeadowSeason(), app.meadowSeason())
    }

    @Test fun settingsSurviveRecreationWithoutChangingFocusRules() {
        val storage = app.getSharedPreferences("guardian_prefs", Context.MODE_PRIVATE)
        storage.edit().putString("app_state", "{}").apply()
        val preferences = MeadowPreferences(app)
        assertTrue(preferences.motion)
        preferences.setMotionEnabled(false)
        preferences.selectSeason(MeadowSeason.SPRING)

        val restored = MeadowPreferences(app)
        assertFalse(restored.motion)
        assertEquals(MeadowSeason.SPRING, restored.season)
        assertEquals("{}", storage.getString("app_state", null))
        restored.setMotionEnabled(true)
        assertTrue(MeadowPreferences(app).motion)
    }

    @Test fun seasonUpdatesAllPlacedWidgetsWhileMotionOnlyAffectsTheApp() {
        val preferences = MeadowPreferences(app)
        preferences.selectSeason(MeadowSeason.SUMMER)
        val manager = shadowOf(AppWidgetManager.getInstance(app))
        val ids = manager.createWidgets(MeadowWidget::class.java, R.layout.meadow_widget, 2)
        val main = shadowOf(Looper.getMainLooper())
        main.idle()
        fun scene(id: Int) = manager.getViewFor(id).findViewById<ImageView>(R.id.meadow_art).drawable as BitmapDrawable
        val summer = scene(ids.first())
        preferences.setMotionEnabled(false)
        main.idle()
        assertSame(summer, scene(ids.first()))

        preferences.selectSeason(MeadowSeason.WINTER)
        main.idle()
        for (id in ids) assertFalse(summer.bitmap.sameAs(scene(id).bitmap))
        preferences.selectSeason(MeadowSeason.SUMMER)
        main.idle()
        for (id in ids) assertTrue(summer.bitmap.sameAs(scene(id).bitmap))
    }
}
