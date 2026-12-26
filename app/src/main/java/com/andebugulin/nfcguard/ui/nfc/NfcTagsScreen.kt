package com.andebugulin.nfcguard.ui.nfc

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.Mode
import com.andebugulin.nfcguard.NfcTag
import com.andebugulin.nfcguard.NfcToggleLogic
import com.andebugulin.nfcguard.PuckEligibility
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.ui.GrassPalette.Amber
import com.andebugulin.nfcguard.ui.GrassPalette.Coral
import com.andebugulin.nfcguard.ui.GrassPalette.Cream
import com.andebugulin.nfcguard.ui.GrassPalette.Fog
import com.andebugulin.nfcguard.ui.GrassPalette.Lime
import com.andebugulin.nfcguard.ui.GrassPalette.Line
import com.andebugulin.nfcguard.ui.GrassPalette.Moss
import com.andebugulin.nfcguard.ui.GrassPalette.Night
import com.andebugulin.nfcguard.ui.GrassPalette.Panel
import com.andebugulin.nfcguard.ui.GuardianViewModel
import com.andebugulin.nfcguard.ui.TestTags
import com.andebugulin.nfcguard.ui.components.AdaptiveRow
import com.andebugulin.nfcguard.ui.components.DialogKind
import com.andebugulin.nfcguard.ui.components.GuardianDialog
import com.andebugulin.nfcguard.ui.components.SelectableOption
import com.andebugulin.nfcguard.ui.modes.actionLabel
import com.andebugulin.nfcguard.ui.puck.NfcAvailability
import com.andebugulin.nfcguard.ui.puck.PuckButton
import com.andebugulin.nfcguard.ui.puck.PuckLandscape
import com.andebugulin.nfcguard.ui.puck.openNfcSettings
import com.andebugulin.nfcguard.ui.puck.rememberNfcAvailability
import com.andebugulin.nfcguard.ui.components.ScreenHeader
import com.andebugulin.nfcguard.ui.safety.SafeRegimeChallengeDialog

@Composable
internal fun NfcTagsScreen(
    viewModel: GuardianViewModel,
    scannedNfcTagId: MutableState<String?>,
    nfcRegistrationMode: MutableState<Boolean>,
    onBack: () -> Unit,
    nfc: NfcAvailability,
    onPractice: (() -> Unit)? = null,
    onReplace: ((String) -> Unit)? = null,
    onModes: (() -> Unit)? = null
) {
    val state by viewModel.appState.collectAsStateWithLifecycle()
    val duration by viewModel.challengeDurationSeconds.collectAsStateWithLifecycle()
    var scanning by rememberSaveable { mutableStateOf(false) }
    var pendingId by rememberSaveable { mutableStateOf<String?>(null) }
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    var linkId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteId by remember { mutableStateOf<String?>(null) }
    var challengeId by remember { mutableStateOf<String?>(null) }
    var revealId by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()

    // Only the scanner claims tag events. Elsewhere MainActivity handles normal taps.
    DisposableEffect(scanning, nfcRegistrationMode) {
        nfcRegistrationMode.value = scanning
        onDispose { nfcRegistrationMode.value = false }
    }
    LaunchedEffect(scannedNfcTagId.value) {
        if (scanning) scannedNfcTagId.value?.let {
            pendingId = it
            scannedNfcTagId.value = null
        }
    }
    fun closeScanner() {
        if (state.nfcTags.any { it.id == pendingId }) revealId = pendingId
        pendingId = null
        scanning = false
    }

    val empty = state.nfcTags.isEmpty()
    val suggestMode = !empty && state.modes.isEmpty() && onModes != null
    // Wait for the repository to publish a newly added tag before revealing it.
    LaunchedEffect(revealId, state.nfcTags, suggestMode) {
        val id = revealId ?: return@LaunchedEffect
        val index = state.nfcTags.indexOfFirst { it.id == id }
        if (index >= 0) {
            val headerItems = if (suggestMode) 2 else 1
            listState.scrollToItem(if (index == 0) 0 else headerItems + index)
            revealId = null
        }
    }
    Box(Modifier.fillMaxSize().background(Night).windowInsetsPadding(WindowInsets.systemBars),
        contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxSize()) {
            ScreenHeader(title = stringResource(R.string.home_nfc_tags), onBack = onBack) {
                if (!empty && nfc == NfcAvailability.READY) {
                    TextButton(onClick = { scanning = true },
                        modifier = Modifier.heightIn(min = 48.dp).testTag(TestTags.NfcTags.REGISTER)) {
                        Icon(Icons.Default.Nfc, null, Modifier.size(20.dp), tint = Lime)
                        Spacer(Modifier.width(7.dp))
                        Text(stringResource(R.string.nfc_scan), fontWeight = FontWeight.Bold, color = Cream)
                    }
                }
            }
            LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(
                start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp
            ), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (nfc != NfcAvailability.READY) {
                    item { NfcNotice(nfc) }
                } else if (empty) {
                    item {
                        Surface(color = Panel, shape = RoundedCornerShape(28.dp)) {
                            Column {
                                Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text(stringResource(R.string.nfc_first_tag), color = Cream,
                                        fontSize = 28.sp, fontWeight = FontWeight.Bold,
                                        modifier = Modifier.semantics { heading() })
                                    Text(stringResource(R.string.nfc_first_detail), color = Fog,
                                        fontSize = 16.sp, lineHeight = 22.sp)
                                }
                                PuckLandscape(daylight = true)
                            }
                        }
                    }
                    item {
                        PuckButton(actionLabel(R.string.tags_register_tag), { scanning = true },
                            Modifier.testTag(TestTags.NfcTags.REGISTER))
                    }
                } else {
                    item {
                        Text(stringResource(R.string.nfc_scan_help), color = Fog, fontSize = 15.sp, lineHeight = 21.sp)
                    }
                }
                if (suggestMode) {
                    item {
                        Surface(onClick = onModes, color = Moss, shape = RoundedCornerShape(20.dp)) {
                            Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Icon(Icons.Default.Add, null, tint = Lime)
                                Text(stringResource(R.string.nfc_link_guide), color = Cream,
                                    modifier = Modifier.weight(1f), fontSize = 15.sp, lineHeight = 21.sp)
                                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Fog)
                            }
                        }
                    }
                }
                items(state.nfcTags, key = { it.id }) { tag ->
                    TagCard(tag, state, onEdit = { editId = tag.id }, onDelete = { deleteId = tag.id }, nfc = nfc,
                        onReplace = onReplace, onLinkModes = { linkId = tag.id })
                }
                if (onPractice != null && nfc != NfcAvailability.UNAVAILABLE) {
                    item { TapCheckLink(onPractice) }
                }
            }
        }
    }

    if (scanning) {
        TagRegistration(
            scannedTagId = pendingId,
            existingTagIds = state.nfcTags.map { it.id }.toSet(),
            existingNames = state.nfcTags.map { it.name },
            knownName = state.nfcTags.find { it.id == pendingId }?.name,
            nfc = nfc,
            onDismiss = ::closeScanner,
            onSave = { tagId, name ->
                if (viewModel.addNfcTag(tagId, name)) {
                    revealId = tagId
                    closeScanner()
                }
            }
        )
    }
    state.nfcTags.find { it.id == editId }?.let { tag ->
        NfcTagEditDialog(tag, state.nfcTags.filter { it.id != tag.id }.map { it.name },
            onDismiss = { editId = null }, onSave = { name ->
                viewModel.updateNfcTag(tag.id, name)
                editId = null
            })
    }
    state.nfcTags.find { it.id == linkId }?.let { tag ->
        LinkModesDialog(tag, state, onModes = onModes, onDismiss = { linkId = null }, onConfirm = { ids ->
            viewModel.setModesForTag(tag.id, ids)
            linkId = null
        })
    }
    state.nfcTags.find { it.id == deleteId }?.let { tag ->
        val linked = state.modes.filter { tag.id in it.effectiveNfcTagIds }
        val active = linked.any { it.id in state.activeModes }
        GuardianDialog(
            title = stringResource(R.string.tags_delete_nfc_tag),
            kind = DialogKind.Delete,
            confirmLabel = stringResource(if (active) R.string.tags_continue else R.string.modes_delete),
            confirmColor = Coral,
            confirmModifier = Modifier.testTag(TestTags.NfcTags.DELETE_CONFIRM),
            dismissLabel = stringResource(R.string.home_cancel),
            dismissModifier = Modifier.testTag(TestTags.NfcTags.DELETE_CANCEL),
            onDismiss = { deleteId = null },
            onConfirm = {
                deleteId = null
                if (active) challengeId = tag.id else viewModel.deleteNfcTag(tag.id)
            }
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(tag.name, color = Cream, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text(stringResource(R.string.nfc_confirm_removal), color = Fog)
                if (linked.isNotEmpty()) Text(linked.joinToString { it.name }, color = Cream)
                if (linked.any { it.tapToToggle }) Text(stringResource(R.string.nfc_unpair), color = Amber)
                if (linked.any { it.effectiveNfcTagIds.size == 1 }) Text(stringResource(R.string.nfc_last_link), color = Amber)
                if (active) Text(stringResource(R.string.tags_this_tag_has_active_modes), color = Amber)
            }
        }
    }
    state.nfcTags.find { it.id == challengeId }?.let { tag ->
        SafeRegimeChallengeDialog(
            actionDescription = stringResource(R.string.tags_delete_challenge, tag.name),
            totalDurationSeconds = duration,
            onComplete = { viewModel.deleteNfcTag(tag.id); challengeId = null },
            onCancel = { challengeId = null }
        )
    }
}

@Composable
private fun NfcNotice(nfc: NfcAvailability) {
    val context = LocalContext.current
    val off = nfc == NfcAvailability.OFF
    Surface(modifier = Modifier.fillMaxWidth(), color = Panel, shape = RoundedCornerShape(24.dp)) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(if (off) R.string.tg_nfc_off else R.string.tg_nfc_unavailable),
                fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Amber)
            Text(stringResource(if (off) R.string.nfc_turn_on else R.string.nfc_no_reader),
                fontSize = 15.sp, lineHeight = 21.sp, color = Fog)
            if (off) PuckButton(stringResource(R.string.tg_nfc_settings), { context.openNfcSettings() })
        }
    }
}

@Composable
fun NfcTagCard(
    tag: NfcTag,
    modes: List<Mode>,
    activeModes: Set<String>,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onLinkModes: () -> Unit
) = TagCard(tag, AppState(modes = modes, activeModes = activeModes, nfcTags = listOf(tag)),
    onEdit, onDelete, onLinkModes)

@Composable
private fun TagCard(
    tag: NfcTag,
    state: AppState,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onLinkModes: () -> Unit,
    nfc: NfcAvailability = NfcAvailability.READY,
    onReplace: ((String) -> Unit)? = null
) {
    val linked = state.modes.filter { tag.id in it.effectiveNfcTagIds }
    // A dedicated puck consumes the tap before wildcard rules get a chance to unlock.
    val outcome = remember(state, tag.id) { NfcToggleLogic.apply(state, tag.id).outcome }
    val ordinary = outcome == NfcToggleLogic.Outcome.USE_STOCK_UNLOCK
    val wildcard = if (!ordinary) emptyList() else state.modes.filter {
        val ids = it.effectiveNfcTagIds
        tag.id !in ids && (ids.isEmpty() || "ANY" in ids)
    }
    val active = (linked + wildcard).any { it.id in state.activeModes }
    val status = when (outcome) {
        NfcToggleLogic.Outcome.BLOCKED -> R.string.nfc_start
        NfcToggleLogic.Outcome.UNBLOCKED -> R.string.nfc_stop
        NfcToggleLogic.Outcome.UNAVAILABLE -> R.string.tg_review_puck
        else -> when {
            active -> R.string.nfc_available
            linked.isEmpty() && wildcard.isEmpty() -> R.string.nfc_unlinked
            else -> R.string.nfc_standby
        }
    }
    val unavailable = outcome == NfcToggleLogic.Outcome.UNAVAILABLE
    val accent = if (unavailable) Amber else if (!ordinary || active) Lime else Fog
    Surface(
        modifier = Modifier.fillMaxWidth().testTag(TestTags.NfcTags.card(tag.id)),
        shape = RoundedCornerShape(24.dp), color = Panel,
        border = if (active || unavailable) BorderStroke(1.dp, accent.copy(alpha = .6f)) else null
    ) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
            AdaptiveRow(
                modifier = Modifier.fillMaxWidth(), spacing = 4.dp,
                main = {
                    Text(tag.name, color = Cream, fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 27.sp,
                        modifier = Modifier.semantics { heading() })
                },
                trailing = {
                    Row {
                        IconButton(onClick = onEdit, modifier = Modifier.testTag(TestTags.NfcTags.rename(tag.id))) {
                            Icon(Icons.Default.Edit, stringResource(R.string.nfc_edit_desc, tag.name),
                                Modifier.size(20.dp), tint = Cream)
                        }
                        IconButton(onClick = onDelete, modifier = Modifier.testTag(TestTags.NfcTags.delete(tag.id))) {
                            Icon(Icons.Default.DeleteOutline, stringResource(R.string.nfc_delete_desc, tag.name),
                                Modifier.size(21.dp), tint = Fog)
                        }
                    }
                }
            )
            if (nfc == NfcAvailability.READY || unavailable) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(if (ordinary) Icons.Default.LockOpen else Icons.Default.Nfc, null, Modifier.size(19.dp), tint = accent)
                    Text(stringResource(status), color = accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (unavailable) {
                    Text(stringResource(R.string.touch_grass_unavailable), color = Fog, fontSize = 14.sp)
                } else if (linked.isEmpty()) {
                    Text(stringResource(R.string.tg_tag_not_linked), color = Fog, fontSize = 15.sp)
                }
                for (mode in linked + wildcard) {
                    val label = when {
                        mode in wildcard -> R.string.nfc_tap_any
                        mode.tapToToggle -> R.string.tg_tag_toggle_mode
                        else -> R.string.tg_tag_unlock_mode
                    }
                    Column {
                        Text(if (unavailable) mode.name else stringResource(label, mode.name),
                            fontSize = 15.sp, color = if (mode.id in state.activeModes) Cream else Fog, lineHeight = 20.sp)
                        if (ordinary && mode.effectiveNfcTagIds.isNotEmpty()) {
                            mode.getLimitForTag(tag.id)?.let { minutes ->
                                val duration = when {
                                    minutes < 60 -> stringResource(R.string.tg_minutes, minutes)
                                    minutes % 60 == 0L -> stringResource(R.string.nfc_hours, minutes / 60)
                                    else -> stringResource(R.string.tg_hours_minutes, minutes / 60, minutes % 60)
                                }
                                Text(stringResource(R.string.nfc_break_limit, duration), fontSize = 14.sp,
                                    color = Amber, lineHeight = 19.sp)
                            }
                        }
                    }
                }
            }
            HorizontalDivider(color = Line.copy(alpha = .65f))
            if (onReplace != null && nfc != NfcAvailability.UNAVAILABLE) {
                val description = stringResource(R.string.replace_named, tag.name)
                Surface(onClick = { onReplace(tag.id) }, color = Panel, shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().testTag("replace:open")
                        .semantics { contentDescription = description }) {
                    Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(Icons.Default.SwapHoriz, null, Modifier.size(20.dp), tint = Lime)
                        Text(stringResource(R.string.replace_title), color = Cream, fontSize = 15.sp,
                            fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(20.dp), tint = Fog)
                    }
                }
            }
            val linkAction = stringResource(R.string.nfc_link_desc, tag.name)
            Surface(onClick = onLinkModes, color = Panel, shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().testTag(TestTags.NfcTags.linkModes(tag.id))
                    .semantics { contentDescription = linkAction }) {
                Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Default.Link, null, Modifier.size(20.dp), tint = Lime)
                    Text(if (ordinary) actionLabel(R.string.tags_link_modes) else stringResource(R.string.nfc_paired),
                        color = Cream, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(20.dp), tint = Fog)
                }
            }
        }
    }
}

@Composable
private fun LinkModesDialog(
    tag: NfcTag,
    state: AppState,
    onModes: (() -> Unit)?,
    onDismiss: () -> Unit,
    onConfirm: (Set<String>) -> Unit
) {
    val initial = state.modes.filter { tag.id in it.effectiveNfcTagIds }.map { it.id }.toSet()
    var selected by rememberSaveable(tag.id, initial) { mutableStateOf(initial) }
    val dedicated = state.modes.filter { it.tapToToggle && PuckEligibility.issue(state, it) == null }
    val paired = dedicated.any { it.id in initial }
    val readOnly = paired || dedicated.size == state.modes.size
    val manage = readOnly && onModes != null
    val lastLink = state.modes.any { it.id !in selected && it.effectiveNfcTagIds.singleOrNull() == tag.id }
    GuardianDialog(
        title = if (paired) stringResource(R.string.nfc_paired) else stringResource(R.string.tags_link_modes),
        kind = DialogKind.Edit,
        confirmLabel = stringResource(if (manage) R.string.tg_manage_modes else R.string.modes_save),
        confirmEnabled = manage || (!readOnly && selected != initial),
        onConfirm = {
            if (manage) {
                onDismiss()
                onModes?.invoke()
            } else onConfirm(selected)
        },
        confirmModifier = if (manage) Modifier else Modifier.testTag(TestTags.NfcTags.LINK_SAVE),
        dismissLabel = stringResource(if (readOnly) R.string.home_close else R.string.home_cancel),
        onDismiss = onDismiss,
        dismissModifier = Modifier.testTag(TestTags.NfcTags.LINK_CANCEL)
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tag.name, color = Cream, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Text(stringResource(when {
                state.modes.isEmpty() -> R.string.tags_create_a_mode_first
                paired -> R.string.nfc_paired_detail
                readOnly -> R.string.nfc_no_free_modes
                else -> R.string.nfc_link_hint
            }), color = Fog, fontSize = 15.sp, lineHeight = 21.sp)
            if (lastLink) Text(stringResource(R.string.nfc_last_link), color = Amber, fontSize = 14.sp)
            for (mode in state.modes) {
                if (paired && mode.id !in initial) continue
                SelectableOption(
                    label = if (mode.tapToToggle) stringResource(R.string.tg_tag_toggle_mode, mode.name) else mode.name,
                    selected = mode.id in selected,
                    enabled = !paired && mode !in dedicated,
                    onSelect = { selected = if (mode.id in selected) selected - mode.id else selected + mode.id },
                    modifier = Modifier.testTag(TestTags.NfcTags.linkOption(mode.id))
                )
            }
        }
    }
}

@Composable
fun NfcTagRegistrationDialog(
    scannedTagId: String?,
    existingTagIds: Set<String> = emptySet(),
    existingNames: List<String> = emptyList(),
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit
) = TagRegistration(scannedTagId, existingTagIds, existingNames, null, rememberNfcAvailability(), onDismiss, onSave)

@Composable
private fun TagRegistration(
    scannedTagId: String?,
    existingTagIds: Set<String>,
    existingNames: List<String>,
    knownName: String?,
    nfc: NfcAvailability,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit
) {
    // Keep a draft for the sticker that was scanned. A different sticker starts fresh.
    var name by rememberSaveable(scannedTagId) { mutableStateOf("") }
    val duplicate = scannedTagId in existingTagIds
    val nameExists = existingNames.any { it.equals(name.trim(), ignoreCase = true) }
    val canSave = !scannedTagId.isNullOrBlank() && !duplicate && name.isNotBlank() && !nameExists
    GuardianDialog(
        title = stringResource(R.string.tags_register_nfc_tag),
        confirmLabel = stringResource(R.string.tags_register),
        confirmEnabled = canSave,
        confirmModifier = Modifier.testTag(TestTags.NfcTags.REGISTER_CONFIRM),
        onConfirm = { if (canSave) onSave(scannedTagId, name.trim()) },
        dismissLabel = stringResource(if (knownName == null) R.string.home_cancel else R.string.nfc_show_tag),
        dismissModifier = Modifier.testTag(TestTags.NfcTags.REGISTER_CANCEL),
        onDismiss = onDismiss
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            when {
                scannedTagId.isNullOrBlank() && nfc != NfcAvailability.READY -> NfcNotice(nfc)
                scannedTagId.isNullOrBlank() -> {
                    Box(Modifier.size(56.dp).background(Moss, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.Nfc, null, Modifier.size(28.dp), tint = Lime)
                    }
                    Text(stringResource(R.string.tags_tap_nfc_tag), fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Cream)
                    Text(stringResource(R.string.tg_pair_scan_hint), fontSize = 16.sp, color = Fog, lineHeight = 22.sp)
                }
                duplicate -> {
                    Text(stringResource(R.string.tags_tag_already_registered), color = Amber, fontWeight = FontWeight.Bold,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    if (knownName != null) Text(knownName, fontSize = 21.sp, color = Cream, fontWeight = FontWeight.Bold)
                    Text(stringResource(if (knownName == null) R.string.tags_this_nfc_tag_is_already
                        else R.string.nfc_known_tag), color = Fog)
                }
                else -> {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.CheckCircle, null, tint = Lime)
                        Text(stringResource(R.string.tags_tag_detected), color = Lime, fontWeight = FontWeight.Bold,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    }
                    TagNameField(name, { name = it }, nameExists, TestTags.NfcTags.REGISTER_NAME_INPUT)
                }
            }
        }
    }
}

@Composable
fun NfcTagEditDialog(
    tag: NfcTag,
    existingNames: List<String> = emptyList(),
    onDismiss: () -> Unit,
    onSave: (String) -> Unit
) {
    var name by rememberSaveable(tag.id) { mutableStateOf(tag.name) }
    val nameExists = !name.trim().equals(tag.name, ignoreCase = true) &&
        existingNames.any { it.equals(name.trim(), ignoreCase = true) }
    GuardianDialog(
        title = stringResource(R.string.tags_rename_nfc_tag),
        kind = DialogKind.Edit,
        confirmLabel = stringResource(R.string.modes_save),
        confirmEnabled = name.isNotBlank() && !nameExists,
        onConfirm = { onSave(name.trim()) },
        confirmModifier = Modifier.testTag(TestTags.NfcTags.RENAME_SAVE),
        dismissLabel = stringResource(R.string.home_cancel),
        onDismiss = onDismiss
    ) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            TagNameField(name, { name = it }, nameExists, TestTags.NfcTags.RENAME_INPUT)
        }
    }
}

@Composable
private fun TagNameField(name: String, onChange: (String) -> Unit, duplicate: Boolean, target: String) {
    OutlinedTextField(
        value = name,
        onValueChange = { if (it.length <= 30) onChange(it) },
        singleLine = true,
        isError = duplicate,
        label = { Text(actionLabel(R.string.tags_tag_name)) },
        placeholder = { Text(stringResource(R.string.nfc_name_hint)) },
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = Night, unfocusedContainerColor = Night, errorContainerColor = Night,
            focusedBorderColor = Lime, unfocusedBorderColor = Fog, errorBorderColor = Coral,
            cursorColor = Lime, focusedTextColor = Cream, unfocusedTextColor = Cream, errorTextColor = Cream,
            focusedLabelColor = Lime, unfocusedLabelColor = Fog, errorLabelColor = Coral
        ),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth().testTag(target),
        supportingText = {
            if (duplicate) Text(stringResource(R.string.tags_a_tag_with_this_name), color = Coral, fontSize = 14.sp)
            else Text(stringResource(R.string.modes_name_length, name.length, 30), color = Fog, fontSize = 14.sp)
        }
    )
}
