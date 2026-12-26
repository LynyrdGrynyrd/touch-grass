package com.andebugulin.nfcguard.ui.puck

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.andebugulin.nfcguard.widget.MeadowWidget

private const val SEASON = "meadow_season"
private const val MOTION = "meadow_motion"

// The existing private file is excluded from cloud backup and device transfer.
// Keep presentation choices separate from the app_state value that drives blocking.
private fun Context.meadowStorage() = getSharedPreferences("guardian_prefs", Context.MODE_PRIVATE)

private fun SharedPreferences.selectedSeason(): MeadowSeason? {
    val key = getString(SEASON, null)
    return MeadowSeason.entries.firstOrNull { it.name == key }
}

/** Widget and service surfaces use the same selection, even in a fresh service process. */
internal fun Context.meadowSeason(): MeadowSeason = meadowStorage().selectedSeason() ?: currentMeadowSeason()

private fun Context.meadowMotionEnabled(): Boolean = meadowStorage().getBoolean(MOTION, true)

/** A service window has no LocalMeadowMotion provider. Follow the same switch while attached. */
internal fun Context.observeBlockerMotion(onChange: (Boolean) -> Unit): () -> Unit {
    val prefs = meadowStorage()
    fun refresh() = onChange(meadowMotionEnabled() && allowsMeadowMotion())
    val preference = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == MOTION || key == null) refresh()
    }
    val stop = observeMeadowMotion(::refresh)
    prefs.registerOnSharedPreferenceChangeListener(preference)
    refresh()
    return {
        prefs.unregisterOnSharedPreferenceChangeListener(preference)
        stop()
    }
}

@Stable
internal class MeadowPreferences(
    context: Context,
    private val calendar: () -> MeadowSeason = { currentMeadowSeason() }
) {
    private val app = context.applicationContext
    private val prefs = app.meadowStorage()
    private var calendarSeason by mutableStateOf(calendar())

    var season by mutableStateOf(prefs.selectedSeason())
        private set
    var motion by mutableStateOf(app.meadowMotionEnabled())
        private set
    val effectiveSeason: MeadowSeason get() = season ?: calendarSeason

    fun selectSeason(selection: MeadowSeason?) {
        if (selection == season) return
        prefs.edit { putString(SEASON, selection?.name) }
        refresh()
    }

    fun setMotionEnabled(enabled: Boolean) {
        if (motion == enabled) return
        prefs.edit { putBoolean(MOTION, enabled) }
        motion = enabled
    }

    // Re-evaluate calendar mode on return without scheduling background work.
    internal fun refresh() {
        val previous = effectiveSeason
        calendarSeason = calendar()
        season = prefs.selectedSeason()
        motion = prefs.getBoolean(MOTION, true)
        MeadowWidget.refresh(app, seasonChanged = previous != effectiveSeason)
    }
}

@Composable
internal fun rememberMeadowPreferences(): MeadowPreferences {
    val app = LocalContext.current.applicationContext
    val preferences = remember(app) { MeadowPreferences(app) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { preferences.refresh() }
    return preferences
}
