package com.andebugulin.nfcguard.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Path
import android.widget.RemoteViews
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.graphics.createBitmap
import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.data.AppStateRepository
import com.andebugulin.nfcguard.data.Permissions
import com.andebugulin.nfcguard.data.StatsRepository
import com.andebugulin.nfcguard.service.BlockerService
import com.andebugulin.nfcguard.ui.GrassPalette
import com.andebugulin.nfcguard.ui.MainActivity
import com.andebugulin.nfcguard.ui.puck.MeadowSeason
import com.andebugulin.nfcguard.ui.puck.drawPuckLandscape
import com.andebugulin.nfcguard.ui.puck.expectedRules
import com.andebugulin.nfcguard.ui.puck.MeadowMilestone
import com.andebugulin.nfcguard.ui.puck.meadowScene
import com.andebugulin.nfcguard.ui.puck.meadowSeason
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Only these two values reach the launcher. App names, stickers and mode names stay private. */
private data class MeadowFrame(val status: MeadowStatus, val scene: Int)

internal enum class MeadowStatus { ON, OFF, CHECK, ACCESS }

internal fun meadowStatus(
    state: AppState,
    report: BlockerService.Enforcement?,
    idle: Boolean,
    permissions: Boolean
): MeadowStatus = when {
    state.activeModes.isEmpty() -> if (idle && report == null) MeadowStatus.OFF else MeadowStatus.CHECK
    !permissions -> MeadowStatus.ACCESS
    !idle && report == state.expectedRules() -> MeadowStatus.ON
    else -> MeadowStatus.CHECK
}

/**
 * A read-only companion to the mode controls. One subscription serves every
 * placed meadow. It has no alarm, timer or service of its own. Android can
 * discard the process when idle and the next state sync reconnects it.
 */
class MeadowWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        if (ids.isEmpty()) return
        val app = context.applicationContext
        val state = AppStateRepository.getInstance(app).state
        val log = StatsRepository.getInstance(app).log
        fun frame(): MeadowFrame {
            val current = state.value
            val status = meadowStatus(current, BlockerService.enforcement.value, BlockerService.idle.value,
                current.activeModes.isNotEmpty() && Permissions.allEssentialGranted(app))
            return MeadowFrame(status, meadowScene(log.value.completedPuckSessions))
        }

        var displayed = frame()
        manager.updateAppWidget(ids, meadowViews(app, displayed.status, displayed.scene))
        if (observer?.isActive == true) return

        observer = CoroutineScope(Dispatchers.Main).launch {
            val scenes = log.map { meadowScene(it.completedPuckSessions) }.distinctUntilChanged()
            combine(state, BlockerService.enforcement, BlockerService.idle, scenes) { _, _, _, _ ->
                // Always read the latest snapshot when several signals arrive together.
                frame()
            }.collect { next ->
                if (next != displayed) {
                    // A launcher can remove widgets between reading IDs and updating them.
                    runCatching {
                        val active = manager.getAppWidgetIds(ComponentName(app, MeadowWidget::class.java))
                        if (active.isNotEmpty()) {
                            manager.updateAppWidget(active, meadowViews(app, next.status, next.scene))
                            displayed = next
                        }
                    }
                }
            }
        }
    }

    override fun onDisabled(context: Context) {
        observer?.cancel()
        observer = null
    }

    companion object {
        @Volatile private var observer: Job? = null

        /** Also called after a service restart in a fresh process. */
        internal fun refresh(context: Context, seasonChanged: Boolean = false) {
            // A season change affects only the artwork, outside the focus and stats flows.
            if (!seasonChanged && observer?.isActive == true) return
            runCatching {
                val manager = AppWidgetManager.getInstance(context)
                val ids = manager.getAppWidgetIds(ComponentName(context, MeadowWidget::class.java))
                if (ids.isNotEmpty()) {
                    context.sendBroadcast(Intent(context, MeadowWidget::class.java).apply {
                        action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                        putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
                    })
                }
            }
        }
    }
}

internal fun meadowViews(context: Context, status: MeadowStatus, sessions: Int): RemoteViews {
    val flowers = sessions.coerceIn(0, MeadowMilestone.BLOOM.sessions)
    val milestone = MeadowMilestone.latest(sessions)
    val title = context.getString(when (status) {
        MeadowStatus.ON -> R.string.meadow_widget_on
        MeadowStatus.OFF -> R.string.meadow_widget_off
        MeadowStatus.CHECK -> R.string.meadow_widget_check
        MeadowStatus.ACCESS -> R.string.meadow_widget_access
    })
    val tint = when (status) {
        MeadowStatus.ON -> GrassPalette.Lime
        MeadowStatus.OFF -> GrassPalette.Cream
        else -> GrassPalette.Amber
    }
    val count = context.resources.getQuantityString(R.plurals.meadow_widget_flowers, flowers, flowers)
    val open = Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }
    return RemoteViews(context.packageName, R.layout.meadow_widget).apply {
        setTextViewText(R.id.meadow_status, title)
        setTextColor(R.id.meadow_status, tint.toArgb())
        setTextViewText(R.id.meadow_count, count)
        setImageViewBitmap(R.id.meadow_art, meadowBitmap(status == MeadowStatus.ON, sessions, context.meadowSeason()))
        val summary = if (status == MeadowStatus.ACCESS) context.getString(R.string.tap_access) else title
        setContentDescription(R.id.meadow_widget, if (milestone == null || milestone == MeadowMilestone.BLOOM)
            context.getString(R.string.meadow_widget_announce, summary, count)
        else context.getString(R.string.meadow_announce_discovery, summary, count,
            context.getString(milestone.label(status == MeadowStatus.ON))))
        setOnClickPendingIntent(R.id.meadow_widget, PendingIntent.getActivity(
            context, R.id.meadow_widget, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
    }
}

/** A single 231 KiB frame at the illustration's native aspect ratio, shared by every size. */
private fun meadowBitmap(day: Boolean, sessions: Int, season: MeadowSeason): Bitmap {
    val bitmap = createBitmap(360, 164)
    val canvas = Canvas(bitmap)
    canvas.clipPath(Path().apply { addRoundRect(0f, 0f, 360f, 164f, 32f, 32f, Path.Direction.CW) })
    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, androidx.compose.ui.graphics.Canvas(canvas),
        Size(360f, 164f)) {
        drawPuckLandscape(day, sessions, season)
    }
    return bitmap
}
