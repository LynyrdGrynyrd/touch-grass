package com.andebugulin.nfcguard.ui.home

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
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
import androidx.compose.ui.window.Dialog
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
    const val MAX_INPUT = 20

    sealed interface Reading
    data class Valid(val count: Int) : Reading
    enum class Problem(@StringRes val message: Int) : Reading {
        CHARACTERS(R.string.meadow_digits_only),
        LENGTH(R.string.meadow_code_length),
        MISMATCH(R.string.meadow_invalid)
    }

    fun encode(count: Int): String {
        require(count > 0)
        val check = 98 - count * 100L % 97
        return count.toString().padStart(4, '0') + check.toString().padStart(2, '0')
    }

    fun decode(value: String): Int? = (read(value) as? Valid)?.count

    fun read(value: String): Reading {
        if (value.length > MAX_INPUT) return Problem.LENGTH
        // Keep the typed text and cursor intact. Normalize only for comparison.
        val digits = buildString {
            for (char in value) {
                if (char.isWhitespace()) continue
                append(char.digitToIntOrNull() ?: return Problem.CHARACTERS)
            }
        }
        if (digits.length !in 6..12) return Problem.LENGTH
        val count = digits.dropLast(2).toIntOrNull() ?: return Problem.MISMATCH
        return if (count > 0 && encode(count) == digits) Valid(count) else Problem.MISMATCH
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
    val candidate = if (page == JournalPage.REVIEW) MeadowCode.decode(input) else null
    fun finishTransfer() {
        input = ""
        page = JournalPage.JOURNAL
    }
    fun back() {
        when (page) {
            JournalPage.JOURNAL -> onBack()
            JournalPage.REVIEW -> page = JournalPage.TRANSFER
            else -> finishTransfer()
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
                            Discoveries(count, preferences)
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
                            val preserved = candidate <= count
                            if (preserved) Text(stringResource(R.string.meadow_preserved), color = Lime,
                                fontSize = 16.sp, lineHeight = 22.sp,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                            LandscapeCard(candidate, preferences)
                            Text(stringResource(R.string.meadow_local_count, count),
                                color = Fog, fontSize = 16.sp)
                            if (preserved) {
                                PuckButton(stringResource(R.string.tg_done), ::finishTransfer,
                                    Modifier.testTag("meadow:done"))
                            } else {
                                PuckButton(stringResource(R.string.meadow_restore), {
                                    stats.restoreMeadowProgress(candidate)
                                    page = JournalPage.SAVED
                                }, Modifier.testTag("meadow:restore"))
                            }
                            TextButton(::back, Modifier.fillMaxWidth().heightIn(min = 52.dp)
                                .testTag("meadow:cancel")) {
                                Text(stringResource(if (preserved) R.string.meadow_edit_code
                                    else R.string.home_cancel), color = Cream)
                            }
                        }
                        JournalPage.SAVED -> {
                            LandscapeCard(count, preferences)
                            Text(stringResource(R.string.meadow_saved), color = Lime, fontSize = 19.sp,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                            PuckButton(stringResource(R.string.tg_done), ::back,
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
private fun Discoveries(count: Int, preferences: MeadowPreferences) {
    var selected by rememberSaveable { mutableIntStateOf(0) }
    if (selected in 1..count) {
        DiscoveryPreview(selected, preferences) { selected = 0 }
    }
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
                    if (stage == MeadowMilestone.BLOOM) R.string.tap_completed else stage.discovery) {
                    selected = stage.sessions
                }
            }
            if (count >= MeadowDetails.FIRST_HARE) {
                Discovery(MeadowDetails.FIRST_HARE, Icons.Default.CrueltyFree, R.string.meadow_hare) {
                    selected = MeadowDetails.FIRST_HARE
                }
            }
            Discovery(1, Icons.Default.Spa, R.string.meadow_first) { selected = 1 }
        }
    }
}

@Composable
private fun Discovery(session: Int, icon: ImageVector, @StringRes title: Int, onOpen: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("meadow:discovery:$session")
        .clickable(role = Role.Button, onClickLabel = stringResource(R.string.meadow_revisit), onClick = onOpen),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(40.dp).background(Moss, RoundedCornerShape(14.dp)),
            contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = if (session % 2 == 0) Amber else Lime, modifier = Modifier.size(24.dp))
        }
        Text(stringResource(title), color = Cream, fontWeight = FontWeight.SemiBold,
            fontSize = 16.sp, lineHeight = 21.sp, modifier = Modifier.weight(1f))
        Text(stringResource(R.string.meadow_number, session), color = Fog, fontSize = 14.sp)
        Icon(Icons.Default.Visibility, contentDescription = null, tint = Lime, modifier = Modifier.size(20.dp))
    }
}

/** Revisit an earned scene without recording another session or changing Home. */
@Composable
private fun DiscoveryPreview(session: Int, preferences: MeadowPreferences, onClose: () -> Unit) {
    var daylight by rememberSaveable(session) { mutableStateOf(true) }
    val title = when (session) {
        1 -> R.string.meadow_first
        MeadowDetails.FIRST_HARE -> R.string.meadow_hare
        else -> MeadowMilestone.latest(session)?.label(daylight) ?: return
    }
    Dialog(onDismissRequest = onClose) {
        Surface(shape = RoundedCornerShape(24.dp), color = Panel) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 16.dp)
                .testTag("meadow:preview:$session"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.meadow_memory, session), color = Lime,
                    modifier = Modifier.padding(horizontal = 18.dp))
                Text(stringResource(title), fontSize = 22.sp, lineHeight = 28.sp, color = Cream,
                    fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 18.dp)
                        .semantics { heading(); liveRegion = LiveRegionMode.Polite })
                PuckLandscape(daylight, session, preferences.effectiveSeason, preferences.motion,
                    playOnEntry = true, describeScene = true)
                TextButton({ daylight = !daylight }, Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .testTag("meadow:light")) {
                    Text(stringResource(if (daylight) R.string.meadow_revisit_night
                        else R.string.meadow_revisit_day), color = Lime)
                }
                PuckButton(stringResource(R.string.tg_done), onClose,
                    Modifier.padding(horizontal = 16.dp).testTag("meadow:close_preview"))
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Transfer(count: Int, input: String, change: (String) -> Unit, preview: () -> Unit) {
    var problem by rememberSaveable { mutableStateOf<MeadowCode.Problem?>(null) }
    val field = remember { FocusRequester() }
    val errorArea = remember { BringIntoViewRequester() }
    val focus = LocalFocusManager.current
    fun check() {
        when (val reading = MeadowCode.read(input)) {
            is MeadowCode.Problem -> {
                problem = reading
                field.requestFocus()
            }
            is MeadowCode.Valid -> {
                focus.clearFocus()
                preview()
            }
        }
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
    val message = problem?.let { stringResource(it.message) }
    OutlinedTextField(value = input, onValueChange = {
        // Retain one extra character so a long paste can never become a valid prefix.
        change(it.take(MeadowCode.MAX_INPUT + 1))
        problem = null
    }, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().testTag("meadow:code")
        .focusRequester(field).semantics {
            contentDescription = label
            if (message != null) error(message)
        }, isError = message != null, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { check() }),
        colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Cream, unfocusedTextColor = Cream,
            errorTextColor = Cream, cursorColor = Lime, focusedBorderColor = Lime, unfocusedBorderColor = Fog))
    if (message != null) {
        Text(message, color = Amber, fontSize = 16.sp, lineHeight = 22.sp,
            modifier = Modifier.bringIntoViewRequester(errorArea).semantics {
                liveRegion = LiveRegionMode.Polite
            })
        LaunchedEffect(message) { errorArea.bringIntoView() }
    }
    PuckButton(stringResource(R.string.meadow_review), ::check, Modifier.testTag("meadow:review"),
        enabled = input.isNotBlank())
}
