package com.andebugulin.nfcguard.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.ui.GrassPalette.Cream
import com.andebugulin.nfcguard.ui.GrassPalette.Fog
import com.andebugulin.nfcguard.ui.GrassPalette.Lime
import com.andebugulin.nfcguard.ui.GrassPalette.Moss
import com.andebugulin.nfcguard.ui.GrassPalette.Night
import com.andebugulin.nfcguard.ui.GrassPalette.Panel
import com.andebugulin.nfcguard.ui.components.ScreenHeader
import com.andebugulin.nfcguard.ui.puck.*

internal val LocalMeadowPreferences = staticCompositionLocalOf<MeadowPreferences?> { null }

/** Preview light and flowers are local to this screen. Only season and motion are preferences. */
@Composable
internal fun MeadowOptions(
    preferences: MeadowPreferences,
    previewSessions: Int = 0,
    onBack: () -> Unit
) {
    var milestone by rememberSaveable {
        mutableStateOf(MeadowMilestone.latest(previewSessions) ?: MeadowMilestone.BLOOM)
    }
    var day by rememberSaveable { mutableStateOf(true) }
    val scroll = rememberScrollState()
    var journal by rememberSaveable { mutableStateOf(false) }
    if (journal) {
        MeadowJournal(previewSessions, preferences) { journal = false }
        return
    }
    val stages = MeadowMilestone.entries
    fun step(offset: Int) {
        milestone = stages[(milestone.ordinal + offset + stages.size) % stages.size]
    }
    val names = stringArrayResource(R.array.meadow_names)
    val season = preferences.effectiveSeason
    val background = stringResource(if (day) R.string.meadow_day_description else R.string.meadow_night_description,
        names[season.ordinal])
    val title = stringResource(milestone.label(day))
    val description = if (milestone == MeadowMilestone.BLOOM) background
        else stringResource(R.string.meadow_preview_art, background, title)
    val icons = listOf(Icons.Default.LocalFlorist, Icons.Default.WbSunny, Icons.Default.Eco, Icons.Default.AcUnit)
    Box(Modifier.fillMaxSize().background(Night).windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 520.dp).fillMaxSize()) {
            ScreenHeader(stringResource(R.string.meadow_options), onBack)
            Column(Modifier.fillMaxWidth().verticalScroll(scroll)
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Surface(shape = RoundedCornerShape(24.dp), color = Panel) {
                    Column {
                        Box(Modifier.semantics { contentDescription = description }) {
                            // Each scene gets its own entrance. Wrapping back to bloom must
                            // not play the growth animation in reverse through every milestone.
                            key(milestone) {
                                PuckLandscape(day, milestone.sessions, season, preferences.motion, playOnEntry = true)
                            }
                        }
                        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { step(-1) }, modifier = Modifier.testTag("meadow:previous")) {
                                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                                    stringResource(R.string.meadow_preview_previous), tint = Lime)
                            }
                            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {
                                liveRegion = LiveRegionMode.Polite
                            }, horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(pluralStringResource(R.plurals.meadow_preview_count,
                                    milestone.sessions, milestone.sessions), color = Fog,
                                    fontSize = 14.sp, lineHeight = 19.sp,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                                Text(title, color = Cream, fontSize = 18.sp, lineHeight = 23.sp,
                                    fontWeight = FontWeight.Bold,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                            }
                            IconButton(onClick = { step(1) }, modifier = Modifier.testTag("meadow:next")) {
                                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    stringResource(R.string.meadow_preview_next), tint = Lime)
                            }
                        }
                        TextButton(onClick = { day = !day }, modifier = Modifier.fillMaxWidth()
                            .heightIn(min = 52.dp).testTag("meadow:light")) {
                            Icon(if (day) Icons.Default.DarkMode else Icons.Default.WbSunny, null, tint = Lime)
                            Spacer(Modifier.width(10.dp))
                            Text(stringResource(if (day) R.string.meadow_night else R.string.meadow_day),
                                color = Cream, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        }
                    }
                }
                val progress = if (previewSessions > 0)
                    pluralStringResource(R.plurals.meadow_progress_total, previewSessions, previewSessions)
                else stringResource(R.string.meadow_progress_hint)
                Text(progress, color = Fog, fontSize = 15.sp, lineHeight = 21.sp)
                TextButton({ journal = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                    .testTag("meadow:journal"), shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.textButtonColors(containerColor = Moss)) {
                    Icon(Icons.AutoMirrored.Filled.MenuBook, null, tint = Lime)
                    Spacer(Modifier.width(10.dp))
                    Text(stringResource(R.string.meadow_journal), color = Cream, fontWeight = FontWeight.Bold)
                }
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(stringResource(R.string.meadow_pick), color = Cream, fontWeight = FontWeight.Bold,
                        fontSize = 21.sp, modifier = Modifier.semantics { heading() })
                    Text(stringResource(R.string.meadow_about), color = Fog, fontSize = 15.sp, lineHeight = 21.sp)
                }
                Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SeasonChoice(stringResource(R.string.meadow_automatic), Icons.Default.CalendarMonth,
                        null, preferences, Modifier.fillMaxWidth())
                    val width = if (LocalDensity.current.fontScale > 1.2f) 1 else 2
                    MeadowSeason.entries.chunked(width).forEach { seasons ->
                        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            seasons.forEach { option ->
                                SeasonChoice(names[option.ordinal], icons[option.ordinal], option, preferences,
                                    Modifier.weight(1f).fillMaxHeight())
                            }
                        }
                    }
                }
                Column {
                    Row(Modifier.fillMaxWidth().testTag("meadow:motion")
                        .toggleable(preferences.motion, role = Role.Switch, onValueChange = preferences::setMotionEnabled)
                        .heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(stringResource(R.string.meadow_motion), color = Cream, fontWeight = FontWeight.Bold,
                            fontSize = 18.sp, modifier = Modifier.weight(1f))
                        Switch(preferences.motion, onCheckedChange = null, colors = SwitchDefaults.colors(
                            checkedTrackColor = Lime, checkedThumbColor = Night))
                    }
                    Text(stringResource(R.string.meadow_motion_help), color = Fog, fontSize = 15.sp, lineHeight = 21.sp)
                }
            }
        }
    }
}

@Composable
private fun SeasonChoice(label: String, icon: ImageVector, season: MeadowSeason?, preferences: MeadowPreferences,
                         modifier: Modifier) {
    val selected = preferences.season == season
    Row(modifier.clip(RoundedCornerShape(16.dp)).background(if (selected) Lime else Moss)
        .testTag("meadow:${season?.name ?: "auto"}")
        .selectable(selected, role = Role.RadioButton) { preferences.selectSeason(season) }
        .heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        Icon(if (selected) Icons.Default.Check else icon, null, tint = if (selected) Night else Lime,
            modifier = Modifier.size(21.dp))
        Text(label, color = if (selected) Night else Cream, fontSize = 16.sp, lineHeight = 21.sp,
            fontWeight = FontWeight.SemiBold)
    }
}
