package com.andebugulin.nfcguard.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.data.StatsRepository
import com.andebugulin.nfcguard.ui.GrassPalette.Amber
import com.andebugulin.nfcguard.ui.GrassPalette.Cream
import com.andebugulin.nfcguard.ui.GrassPalette.Fog
import com.andebugulin.nfcguard.ui.GrassPalette.Lime
import com.andebugulin.nfcguard.ui.GrassPalette.Moss
import com.andebugulin.nfcguard.ui.GrassPalette.Night
import com.andebugulin.nfcguard.ui.GrassPalette.Panel
import com.andebugulin.nfcguard.ui.components.ScreenHeader
import com.andebugulin.nfcguard.ui.puck.*

/** One number plus two check digits to catch transcription errors. No identity or history. */
internal object MeadowCode {
    fun encode(count: Int): String {
        require(count > 0)
        val check = 98 - count * 100L % 97
        return count.toString().padStart(4, '0') + check.toString().padStart(2, '0')
    }

    fun decode(value: String): Int? {
        if (value.length > 20) return null
        val digits = value.replace(" ", "")
        if (digits.length !in 6..12 || digits.any { it !in '0'..'9' }) return null
        val count = digits.dropLast(2).toIntOrNull() ?: return null
        return count.takeIf { it > 0 && encode(it) == digits }
    }
}

private enum class JournalPage { JOURNAL, TRANSFER, REVIEW, SAVED }

@Composable
internal fun MeadowJournal(
    count: Int,
    preferences: MeadowPreferences,
    onBack: () -> Unit
) {
    val stats = StatsRepository.getInstance(LocalContext.current)
    var page by rememberSaveable { mutableStateOf(JournalPage.JOURNAL) }
    var input by rememberSaveable { mutableStateOf("") }
    val candidate = MeadowCode.decode(input)
    fun back() {
        when (page) {
            JournalPage.JOURNAL -> onBack()
            JournalPage.REVIEW -> page = JournalPage.TRANSFER
            else -> {
                input = ""
                page = JournalPage.JOURNAL
            }
        }
    }
    BackHandler { back() }
    Box(Modifier.fillMaxSize().background(Night).windowInsetsPadding(WindowInsets.safeDrawing)
        .imePadding(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 520.dp).fillMaxSize()) {
            ScreenHeader(stringResource(if (page == JournalPage.JOURNAL) R.string.meadow_journal
                else R.string.meadow_transfer), ::back)
            key(page) {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    when (page) {
                        JournalPage.JOURNAL -> {
                            LandscapeCard(count, preferences)
                            Discoveries(count)
                            TextButton({ page = JournalPage.TRANSFER }, modifier = Modifier.fillMaxWidth()
                                .heightIn(min = 52.dp).testTag("meadow:transfer")) {
                                Icon(Icons.Default.Phonelink, null, tint = Lime)
                                Spacer(Modifier.width(10.dp))
                                Text(stringResource(R.string.meadow_transfer),
                                    color = Cream, fontWeight = FontWeight.Bold)
                            }
                        }
                        JournalPage.TRANSFER -> Transfer(count, input, { input = it }) {
                            page = JournalPage.REVIEW
                        }
                        JournalPage.REVIEW -> if (candidate != null) {
                            LandscapeCard(candidate, preferences)
                            Text(stringResource(R.string.meadow_local_count, count),
                                color = Fog, fontSize = 16.sp)
                            if (candidate > count) {
                                PuckButton(stringResource(R.string.meadow_restore), {
                                    stats.restoreMeadowProgress(candidate)
                                    page = JournalPage.SAVED
                                }, Modifier.testTag("meadow:restore"))
                            } else Text(stringResource(R.string.meadow_preserved), color = Lime)
                            TextButton(::back, Modifier.fillMaxWidth().heightIn(min = 52.dp)
                                .testTag("meadow:cancel")) {
                                Text(stringResource(R.string.home_cancel), color = Cream)
                            }
                        }
                        JournalPage.SAVED -> {
                            LandscapeCard(count, preferences)
                            Text(stringResource(R.string.meadow_saved), color = Lime, fontSize = 19.sp,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                            PuckButton(stringResource(R.string.home_done), ::back,
                                Modifier.testTag("meadow:done"))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LandscapeCard(count: Int, preferences: MeadowPreferences) {
    Surface(color = Panel, shape = RoundedCornerShape(24.dp)) {
        Column {
            PuckLandscape(true, count, preferences.effectiveSeason, preferences.motion)
            val label = stringResource(R.string.meadow_sessions)
            val total = Modifier.padding(18.dp).semantics(mergeDescendants = true) {}
            if (count > 9999 || LocalDensity.current.fontScale > 1.3f) {
                Column(total, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(count.toString(), color = Lime, fontSize = 23.sp, lineHeight = 28.sp,
                        fontWeight = FontWeight.Bold)
                    Text(label, color = Cream, fontSize = 16.sp, lineHeight = 21.sp)
                }
            } else Row(total, verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(count.toString(), color = Lime, fontSize = 29.sp, fontWeight = FontWeight.Bold)
                Text(label, color = Cream, fontSize = 16.sp, lineHeight = 21.sp, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun Discoveries(count: Int) {
    if (count == 0) {
        Text(stringResource(R.string.meadow_empty), color = Fog, fontSize = 16.sp, lineHeight = 22.sp)
        return
    }
    Surface(color = Panel, shape = RoundedCornerShape(22.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            for (stage in MeadowMilestone.entries.asReversed()) {
                if (stage.sessions > count) continue
                val icon = when (stage) {
                    MeadowMilestone.BLOOM -> Icons.Default.LocalFlorist
                    MeadowMilestone.MUSHROOMS -> Icons.Default.Forest
                    MeadowMilestone.CREEK -> Icons.Default.Waves
                    MeadowMilestone.FOX -> Icons.Default.Pets
                    MeadowMilestone.BRIDGE -> Icons.Default.WbTwilight
                    MeadowMilestone.SKY -> Icons.Default.AutoAwesome
                }
                Discovery(stage.sessions, icon,
                    if (stage == MeadowMilestone.BLOOM) R.string.tap_completed else stage.discovery)
            }
            if (count >= MeadowDetails.FIRST_HARE) {
                Discovery(MeadowDetails.FIRST_HARE, Icons.Default.CrueltyFree, R.string.meadow_hare)
            }
            Discovery(1, Icons.Default.Spa, R.string.meadow_first)
        }
    }
}

@Composable
private fun Discovery(session: Int, icon: ImageVector, title: Int) {
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(40.dp).background(Moss, RoundedCornerShape(14.dp)),
            contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = if (session % 2 == 0) Amber else Lime, modifier = Modifier.size(24.dp))
        }
        Text(stringResource(title), color = Cream, fontWeight = FontWeight.SemiBold,
            fontSize = 16.sp, lineHeight = 21.sp, modifier = Modifier.weight(1f))
        Text(stringResource(R.string.meadow_number, session), color = Fog, fontSize = 14.sp)
    }
}

@Composable
private fun Transfer(count: Int, input: String, change: (String) -> Unit, preview: () -> Unit) {
    var invalid by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    fun check() {
        focus.clearFocus()
        invalid = MeadowCode.decode(input) == null
        if (!invalid) preview()
    }
    Text(stringResource(R.string.meadow_transfer_help), color = Fog, fontSize = 16.sp, lineHeight = 22.sp)
    if (count > 0) {
        val digits = MeadowCode.encode(count)
        Surface(shape = RoundedCornerShape(22.dp), color = Panel) {
            Column(Modifier.fillMaxWidth().padding(18.dp).semantics(mergeDescendants = true) {},
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.meadow_your_code), color = Cream, fontWeight = FontWeight.Bold)
                Text(digits.chunked(3).joinToString(" "), color = Lime, fontFamily = FontFamily.Monospace,
                    fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.clearAndSetSemantics {
                        contentDescription = digits.toList().joinToString(" ")
                    })
            }
        }
    }
    Text(stringResource(R.string.meadow_other_code), color = Cream, fontWeight = FontWeight.Bold,
        fontSize = 18.sp, lineHeight = 24.sp)
    val label = stringResource(R.string.meadow_other_code)
    OutlinedTextField(value = input, onValueChange = {
        // Retain one extra character so a long paste can never become a valid prefix.
        change(it.take(21))
        invalid = false
    }, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().testTag("meadow:code")
        .semantics { contentDescription = label }, isError = invalid, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { check() }),
        colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Cream, unfocusedTextColor = Cream,
            errorTextColor = Cream, cursorColor = Lime, focusedBorderColor = Lime, unfocusedBorderColor = Fog))
    if (invalid) Text(stringResource(R.string.meadow_invalid), color = Amber,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    PuckButton(stringResource(R.string.meadow_review), ::check, Modifier.testTag("meadow:review"),
        enabled = input.isNotBlank())
}
