package com.andebugulin.nfcguard.widget

import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.data.AppLogger
import com.andebugulin.nfcguard.data.AppStateRepository
import com.andebugulin.nfcguard.Mode
import com.andebugulin.nfcguard.sync.StateSyncer
import com.andebugulin.nfcguard.ui.MainActivity

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.edit
import java.util.Locale
import kotlinx.coroutines.runBlocking

class GuardianWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (id in appWidgetIds) {
            renderWidget(context, appWidgetManager, id)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)

        val id = intent.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        )
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) return

        when (intent.action) {
            ACTION_PREV_MODE -> cycleMode(context, id, -1)
            ACTION_NEXT_MODE -> cycleMode(context, id, 1)
            ACTION_CYCLE_DURATION -> cycleDuration(context, id)
            ACTION_ACTIVATE -> activateSelectedMode(context, id)
            ACTION_OPEN_APP -> {
                context.startActivity(Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                })
            }
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        val prefs = context.getSharedPreferences(WIDGET_PREFS, Context.MODE_PRIVATE)
        prefs.edit {
            for (id in appWidgetIds) {
                remove("mode_index_$id")
                remove("duration_$id")
            }
        }
    }

    // ======================== Render ========================

    private fun renderWidget(context: Context, manager: AppWidgetManager, widgetId: Int) {
        val views = RemoteViews(context.packageName, R.layout.guardian_widget)
        val appState = loadAppState(context)
        val wPrefs = context.getSharedPreferences(WIDGET_PREFS, Context.MODE_PRIVATE)

        // Launchers can reapply a RemoteViews to an existing layout. Clear
        // the duration hint and action unless this state offers the selector.
        views.setContentDescription(R.id.tv_status, null)
        views.setOnClickPendingIntent(R.id.tv_status, null)

        // Settings button always opens the app
        views.setOnClickPendingIntent(R.id.btn_settings, pending(context, widgetId, ACTION_OPEN_APP, 4))

        val modes = appState.modes
        if (modes.isEmpty()) {
            views.setTextViewText(R.id.tv_mode_name, context.getString(R.string.widget_no_modes))
            views.setViewVisibility(R.id.btn_prev_mode, View.INVISIBLE)
            views.setViewVisibility(R.id.btn_next_mode, View.INVISIBLE)
            views.setTextViewText(R.id.tv_status, context.getString(R.string.widget_create_mode))
            views.setInt(R.id.tv_status, "setTextColor", COLOR_SUBTLE)
            views.setTextViewText(R.id.btn_action, context.getString(R.string.widget_open_app))
            views.setOnClickPendingIntent(R.id.btn_action, pending(context, widgetId, ACTION_OPEN_APP, 4))
            manager.updateAppWidget(widgetId, views)
            return
        }

        val index = wPrefs.getInt("mode_index_$widgetId", 0).coerceIn(0, modes.lastIndex)
        val mode = modes[index]
        val isThisModeActive = appState.activeModes.contains(mode.id)
        val anyActive = appState.activeModes.isNotEmpty()

        views.setTextViewText(R.id.tv_mode_name, mode.name.uppercase())

        // Mode cycling arrows — always wire them, toggle visibility per state
        views.setOnClickPendingIntent(R.id.btn_prev_mode, pending(context, widgetId, ACTION_PREV_MODE, 0))
        views.setOnClickPendingIntent(R.id.btn_next_mode, pending(context, widgetId, ACTION_NEXT_MODE, 1))

        when {
            isThisModeActive -> renderActiveState(views, context, widgetId, appState, mode)
            anyActive -> renderOtherActiveState(views, context, widgetId, wPrefs, appState, mode)
            else -> renderInactiveState(views, context, widgetId, wPrefs)
        }

        manager.updateAppWidget(widgetId, views)
    }

    /** Selected mode is currently active */
    private fun renderActiveState(
        views: RemoteViews, context: Context, widgetId: Int,
        appState: AppState, mode: Mode
    ) {
        views.setViewVisibility(R.id.btn_prev_mode, View.VISIBLE)
        views.setViewVisibility(R.id.btn_next_mode, View.VISIBLE)

        val isTimed = appState.timedModeDeactivations.containsKey(mode.id)
        val statusText = if (isTimed) {
            val endTime = appState.timedModeDeactivations[mode.id] ?: 0
            context.getString(R.string.widget_active_until, formatTime(endTime))
        } else {
            context.getString(R.string.widget_active_nfc)
        }
        views.setTextViewText(R.id.tv_status, statusText)
        views.setInt(R.id.tv_status, "setTextColor", COLOR_TEXT)

        views.setTextViewText(R.id.btn_action, context.getString(R.string.widget_open_app))
        views.setInt(R.id.btn_action, "setBackgroundColor", COLOR_ACTION)
        views.setInt(R.id.btn_action, "setTextColor", COLOR_ON_ACTION)
        views.setOnClickPendingIntent(R.id.btn_action, pending(context, widgetId, ACTION_OPEN_APP, 4))
    }

    /** A different mode is active — check if this one can stack */
    private fun renderOtherActiveState(
        views: RemoteViews, context: Context, widgetId: Int,
        wPrefs: android.content.SharedPreferences, appState: AppState, mode: Mode
    ) {
        views.setViewVisibility(R.id.btn_prev_mode, View.VISIBLE)
        views.setViewVisibility(R.id.btn_next_mode, View.VISIBLE)

        val activeBlockModes = appState.modes
            .filter { appState.activeModes.contains(it.id) }
            .map { it.blockMode }.toSet()
        val wouldConflict = activeBlockModes.isNotEmpty() && !activeBlockModes.contains(mode.blockMode)

        if (wouldConflict) {
            views.setTextViewText(R.id.tv_status, context.getString(R.string.widget_conflicts))
            views.setInt(R.id.tv_status, "setTextColor", COLOR_WARNING)
            views.setTextViewText(R.id.btn_action, context.getString(R.string.widget_open_app))
            views.setInt(R.id.btn_action, "setBackgroundColor", COLOR_SURFACE)
            views.setInt(R.id.btn_action, "setTextColor", COLOR_TEXT)
            views.setOnClickPendingIntent(R.id.btn_action, pending(context, widgetId, ACTION_OPEN_APP, 4))
        } else {
            // Same block type — can stack
            showDurationAndActivate(views, context, widgetId, wPrefs)
        }
    }

    /** No modes active — full activate UI */
    private fun renderInactiveState(
        views: RemoteViews, context: Context, widgetId: Int,
        wPrefs: android.content.SharedPreferences
    ) {
        views.setViewVisibility(R.id.btn_prev_mode, View.VISIBLE)
        views.setViewVisibility(R.id.btn_next_mode, View.VISIBLE)
        showDurationAndActivate(views, context, widgetId, wPrefs)
    }

    /** Shared UI: duration selector + ACTIVATE button */
    private fun showDurationAndActivate(
        views: RemoteViews, context: Context, widgetId: Int,
        wPrefs: android.content.SharedPreferences
    ) {
        val durationIndex = wPrefs.getInt("duration_$widgetId", 0).coerceIn(0, DURATIONS.lastIndex)
        val duration = context.getString(DURATION_LABELS[durationIndex])
        views.setTextViewText(R.id.tv_status, duration)
        views.setContentDescription(R.id.tv_status, context.getString(R.string.widget_change_duration, duration))
        views.setInt(R.id.tv_status, "setTextColor", COLOR_SUBTLE)
        views.setOnClickPendingIntent(R.id.tv_status, pending(context, widgetId, ACTION_CYCLE_DURATION, 2))

        views.setTextViewText(R.id.btn_action, context.getString(R.string.widget_activate))
        views.setInt(R.id.btn_action, "setBackgroundColor", COLOR_ACTION)
        views.setInt(R.id.btn_action, "setTextColor", COLOR_ON_ACTION)
        views.setOnClickPendingIntent(R.id.btn_action, pending(context, widgetId, ACTION_ACTIVATE, 3))
    }

    // ======================== Actions ========================

    private fun cycleMode(context: Context, widgetId: Int, direction: Int) {
        val modes = loadAppState(context).modes
        if (modes.isEmpty()) return
        val wPrefs = context.getSharedPreferences(WIDGET_PREFS, Context.MODE_PRIVATE)
        val current = wPrefs.getInt("mode_index_$widgetId", 0)
        val next = (current + direction).mod(modes.size)
        wPrefs.edit { putInt("mode_index_$widgetId", next) }
        refreshOne(context, widgetId)
    }

    private fun cycleDuration(context: Context, widgetId: Int) {
        val wPrefs = context.getSharedPreferences(WIDGET_PREFS, Context.MODE_PRIVATE)
        val current = wPrefs.getInt("duration_$widgetId", 0)
        wPrefs.edit { putInt("duration_$widgetId", (current + 1) % DURATIONS.size) }
        refreshOne(context, widgetId)
    }

    private fun activateSelectedMode(context: Context, widgetId: Int) {
        val repo = AppStateRepository.getInstance(context)
        val wPrefs = context.getSharedPreferences(WIDGET_PREFS, Context.MODE_PRIVATE)
        val appState = repo.current
        if (appState.modes.isEmpty()) return

        val index = wPrefs.getInt("mode_index_$widgetId", 0).coerceIn(0, appState.modes.lastIndex)
        val mode = appState.modes[index]

        val durationIndex = wPrefs.getInt("duration_$widgetId", 0).coerceIn(0, DURATIONS.lastIndex)
        val durationMinutes = DURATIONS[durationIndex]
        runBlocking {
            repo.updateAt { current, clock ->
                val timedUntil = if (durationMinutes > 0) clock.wall + durationMinutes * 60_000L else null
                val result = com.andebugulin.nfcguard.ModeActivationLogic
                    .applyModeActivation(current, mode.id, timedUntil)
                val next = if (result is com.andebugulin.nfcguard.ModeActivationLogic.ActivateModeResult.Activated) {
                    result.newState
                } else current
                next to Unit
            }
        }
        // All side effects (service, schedule alarms, per-mode timer alarm,
        // widget refresh) dispatched by AppStateRepository via StateSyncer.
    }

    // ======================== Helpers ========================

    private fun loadAppState(context: Context): AppState =
        AppStateRepository.getInstance(context).current

    private fun pending(context: Context, widgetId: Int, action: String, slot: Int): PendingIntent {
        val intent = Intent(context, GuardianWidget::class.java).apply {
            this.action = action
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
        }
        return PendingIntent.getBroadcast(
            context, widgetId * 10 + slot, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun refreshOne(context: Context, widgetId: Int) {
        renderWidget(context, AppWidgetManager.getInstance(context), widgetId)
    }

    // ======================== Companion ========================

    companion object {
        private const val WIDGET_PREFS = "guardian_widget_prefs"

        private const val ACTION_PREV_MODE = "com.andebugulin.nfcguard.WIDGET_PREV"
        private const val ACTION_NEXT_MODE = "com.andebugulin.nfcguard.WIDGET_NEXT"
        private const val ACTION_CYCLE_DURATION = "com.andebugulin.nfcguard.WIDGET_DURATION"
        private const val ACTION_ACTIVATE = "com.andebugulin.nfcguard.WIDGET_ACTIVATE"
        private const val ACTION_OPEN_APP = "com.andebugulin.nfcguard.WIDGET_OPEN_APP"

        // Durations in minutes; 0 = unlimited (until NFC / schedule)
        private val DURATIONS = listOf(0L, 15L, 30L, 60L, 120L)
        private val DURATION_LABELS = listOf(
            R.string.widget_duration_unlimited,
            R.string.widget_duration_15m,
            R.string.widget_duration_30m,
            R.string.widget_duration_1h,
            R.string.widget_duration_2h
        )

        private const val COLOR_TEXT = 0xFFF2F6E9.toInt()
        private const val COLOR_ACTION = 0xFFC8F36C.toInt()
        private const val COLOR_ON_ACTION = 0xFF0D1712.toInt()
        private const val COLOR_SUBTLE = 0xFFBACBBB.toInt()
        private const val COLOR_WARNING = 0xFFFFD17C.toInt()
        private const val COLOR_SURFACE = 0xFF233D2F.toInt()

        /** Call this from anywhere state changes to refresh all widget instances */
        fun notifyAllWidgets(context: Context) {
            MeadowWidget.refresh(context)
            try {
                val manager = AppWidgetManager.getInstance(context)
                val ids = manager.getAppWidgetIds(ComponentName(context, GuardianWidget::class.java))
                if (ids.isNotEmpty()) {
                    val intent = Intent(context, GuardianWidget::class.java).apply {
                        action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                        putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
                    }
                    context.sendBroadcast(intent)
                }
            } catch (_: Exception) { /* widget not placed, ignore */ }
        }

        /** Format epoch millis as "HH:mm:ss" in device local time. */
        private fun formatTime(epochMillis: Long): String {
            val cal = java.util.Calendar.getInstance().apply { timeInMillis = epochMillis }
            return String.format(Locale.getDefault(Locale.Category.FORMAT), "%02d:%02d:%02d",
                cal.get(java.util.Calendar.HOUR_OF_DAY), cal.get(java.util.Calendar.MINUTE),
                cal.get(java.util.Calendar.SECOND))
        }
    }
}
