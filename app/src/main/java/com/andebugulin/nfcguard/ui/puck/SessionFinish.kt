package com.andebugulin.nfcguard.ui.puck

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.StatsLog
import com.andebugulin.nfcguard.ui.GrassPalette.Cream
import com.andebugulin.nfcguard.ui.GrassPalette.Fog
import com.andebugulin.nfcguard.ui.GrassPalette.Lime
import com.andebugulin.nfcguard.ui.GrassPalette.Moss
import com.andebugulin.nfcguard.ui.GrassPalette.Panel

internal val LocalTapOptions = staticCompositionLocalOf<TapOptions?> { null }

/** Display choices stay in the same local-only preferences file as meadow style. */
@Stable
internal class TapOptions(context: Context) {
    private val prefs = context.getSharedPreferences("guardian_prefs", Context.MODE_PRIVATE)
    var returnHome by mutableStateOf(prefs.getBoolean("tap_return_home", false))
        private set
    var recap by mutableStateOf(prefs.getBoolean("tap_finish_card", true))
        private set

    fun chooseHome(value: Boolean) {
        prefs.edit { putBoolean("tap_return_home", value) }
        returnHome = value
    }

    fun chooseRecap(value: Boolean) {
        prefs.edit { putBoolean("tap_finish_card", value) }
        recap = value
    }
}

internal data class SessionFinish(
    val id: Long, val name: String, val minutes: Long?, val attempts: Int?, val sessions: Int
)

/** Keep only totals by day until the next confirmed stop. Never keep package names.
 * If pruning, restart or a reset made the difference unknowable, omit that number. */
internal class AttemptBaseline(log: StatsLog) {
    private val totals = log.days.mapValues { it.value.attemptCount }
    fun delta(log: StatsLog): Int? {
        if (totals.any { (day, count) -> (log.days[day]?.attemptCount ?: 0) < count }) return null
        return log.days.entries.sumOf { (day, stats) ->
            stats.attemptCount.toLong() - (totals[day] ?: 0)
        }.takeIf { it in 0..Int.MAX_VALUE.toLong() }?.toInt()
    }
}

@Composable
internal fun FinishCard(result: SessionFinish, onDone: () -> Unit) {
    val count = result.sessions
    val found = MeadowMilestone.discoveryAt(count)
    var reveal by rememberSaveable(result.id) { mutableStateOf(found != null || count == 1) }
    val play = reveal
    SideEffect { reveal = false }
    Surface(color = Panel, shape = RoundedCornerShape(28.dp),
        modifier = Modifier.fillMaxWidth().testTag("session:finish")) {
        Column {
            Column(Modifier.padding(start = 22.dp, end = 22.dp, top = 22.dp, bottom = 16.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.tap_off, result.name), color = Lime, fontSize = 15.sp,
                    fontWeight = FontWeight.Bold)
                Text(stringResource(R.string.session_space), color = Cream,
                    fontSize = 29.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() })
                val minutes = result.minutes
                val elapsed = when {
                    minutes == null -> null
                    minutes == 0L -> stringResource(R.string.session_brief)
                    minutes < 60L -> stringResource(R.string.tg_minutes, minutes)
                    else -> stringResource(R.string.tg_hours_minutes, minutes / 60, minutes % 60)
                }
                val attempts = result.attempts?.takeIf { it > 0 }?.let {
                    pluralStringResource(R.plurals.session_blocks, it, it)
                }
                if (elapsed != null || attempts != null) {
                    Text(listOfNotNull(elapsed, attempts).joinToString("  ·  "),
                        color = Fog, fontSize = 16.sp, lineHeight = 22.sp)
                }
            }
            PuckLandscape(daylight = false, completedSessions = count, playOnEntry = play,
                describeScene = found == null)
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (found != null || count in 1..MeadowMilestone.BLOOM.sessions) {
                    Surface(color = Moss, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Icon(Icons.Default.AutoAwesome, null, tint = Lime, modifier = Modifier.size(24.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(pluralStringResource(R.plurals.session_total, count, count), color = Lime,
                                    fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                Text(stringResource(found ?: R.string.tap_flower),
                                    color = Cream, fontSize = 16.sp, lineHeight = 22.sp,
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                            }
                        }
                    }
                }
                PuckButton(stringResource(R.string.tg_done), onDone, Modifier.testTag("session:done"))
            }
        }
    }
}
