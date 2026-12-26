package com.andebugulin.nfcguard.ui.modes

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.andebugulin.nfcguard.BlockDecider
import com.andebugulin.nfcguard.BlockMode
import com.andebugulin.nfcguard.Mode
import com.andebugulin.nfcguard.NfcTag
import com.andebugulin.nfcguard.PuckEligibility
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.ui.GrassPalette.Cream
import com.andebugulin.nfcguard.ui.GrassPalette.Fog
import com.andebugulin.nfcguard.ui.GrassPalette.Lime
import com.andebugulin.nfcguard.ui.GrassPalette.Moss
import com.andebugulin.nfcguard.ui.GrassPalette.Night
import com.andebugulin.nfcguard.ui.GrassPalette.Panel
import com.andebugulin.nfcguard.ui.GuardianTheme
import com.andebugulin.nfcguard.ui.TestTags
import com.andebugulin.nfcguard.ui.actionLabel
import com.andebugulin.nfcguard.ui.components.AdaptiveRow
import com.andebugulin.nfcguard.ui.components.FitText
import com.andebugulin.nfcguard.ui.components.GuardianDialog
import com.andebugulin.nfcguard.ui.components.GuardianType
import com.andebugulin.nfcguard.ui.components.ScreenHeader
import com.andebugulin.nfcguard.ui.components.SelectableOption
import com.andebugulin.nfcguard.ui.formatDuration
import com.andebugulin.nfcguard.ui.nfc.NfcTagRegistrationDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Critical-apps list lives in BlockDecider — the picker filters using the
// same set the service uses to allow, so the two can never drift.
private val CRITICAL_SYSTEM_APPS get() = BlockDecider.CRITICAL_SYSTEM_APPS

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModeEditorScreen(
    mode: Mode,
    availableNfcTags: List<NfcTag>,
    allModes: List<Mode> = emptyList(),  // FIX #8: Pass all modes for NFC usage count
    onBack: () -> Unit,
    onSave: (Mode) -> Unit,
    scannedNfcTagId: MutableState<String?>? = null,
    nfcRegistrationMode: MutableState<Boolean>? = null,
    isScheduled: Boolean = false,
    onRegisterTag: (String, String) -> Boolean = { _, _ -> false }
) {
    val context = LocalContext.current
    var selectedApps by rememberSaveable(mode.id) { mutableStateOf(mode.blockedApps.toSet()) }
    var blockMode by rememberSaveable(mode.id) { mutableStateOf(mode.blockMode) }
    var selectedNfcTagIds by rememberSaveable(mode.id) { mutableStateOf(mode.effectiveNfcTagIds.toSet()) }
    var tagUnlockLimits by rememberSaveable(mode.id) { mutableStateOf(mode.tagUnlockLimits) }
    var tapToToggle by rememberSaveable(mode.id) { mutableStateOf(mode.tapToToggle) }
    var intention by rememberSaveable(mode.id) { mutableStateOf(mode.intention) }
    var gentle by rememberSaveable(mode.id) { mutableStateOf(mode.gentle) }
    var focusExpanded by rememberSaveable(mode.id) { mutableStateOf(false) }
    var installedApps by remember { mutableStateOf<List<AppInfo>>(emptyList()) }
    var searchQuery by rememberSaveable(mode.id) { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(true) }

    var tagToConfigureLimit by remember { mutableStateOf<String?>(null) } // tagId or "ANY"
    var showPermanentUnlockWarning by remember { mutableStateOf(false) }

    // Registering a tag from here. Wanting a tag mid-edit used to be a dead
    // end: the only register button lived on the NFC Tags screen, so the user
    // had to abandon the editor and come back.
    var showTagRegistration by rememberSaveable(mode.id) { mutableStateOf(false) }
    var pendingTagId by rememberSaveable(mode.id) { mutableStateOf<String?>(null) }
    val canRegisterTags = scannedNfcTagId != null && nfcRegistrationMode != null

    // The same handshake NfcTagsScreen uses: while our dialog is open the
    // Activity must route taps to us for capture instead of treating them as
    // unlock attempts. Only one screen can be composed at a time, so the two
    // registration sites cannot both claim the flag.
    if (canRegisterTags) {
        DisposableEffect(showTagRegistration, nfcRegistrationMode) {
            nfcRegistrationMode!!.value = showTagRegistration
            onDispose { nfcRegistrationMode!!.value = false }
        }
        LaunchedEffect(scannedNfcTagId!!.value, showTagRegistration) {
            val scanned = scannedNfcTagId.value
            if (scanned != null && showTagRegistration) {
                pendingTagId = scanned
                scannedNfcTagId.value = null
            }
        }
    }

    LaunchedEffect(Unit) {
        isLoading = true
        withContext(Dispatchers.IO) {
            val apps = loadInstalledApps(context).sortedBy { it.appName.lowercase() }
            withContext(Dispatchers.Main) {
                installedApps = apps
                isLoading = false
            }
        }
    }

    // Ensure that if no tags are selected, the wildcard "ANY" (Any other tag) is selected automatically
    LaunchedEffect(selectedNfcTagIds, tapToToggle) {
        if (!tapToToggle && selectedNfcTagIds.isEmpty()) {
            selectedNfcTagIds = setOf("ANY")
        }
    }

    var selectedOnly by rememberSaveable(mode.id) { mutableStateOf(false) }
    val filteredApps = remember(installedApps, searchQuery, selectedOnly, selectedApps) {
        val query = searchQuery.trim()
        installedApps.filter {
            (!selectedOnly || it.packageName in selectedApps) && it.appName.contains(query, ignoreCase = true)
        }
    }
    // Imported modes can contain apps absent on this device. Make those
    // entries removable, without silently dropping them during a routine save.
    val missingApps = remember(installedApps, selectedApps, selectedOnly, searchQuery) {
        if (!selectedOnly) emptyList() else {
            val known = installedApps.mapTo(hashSetOf()) { it.packageName }
            selectedApps.filter { it !in known && it.contains(searchQuery.trim(), ignoreCase = true) }
        }
    }

    // FIX #8: Count how many OTHER modes use each NFC tag (excluding the current mode being edited)
    val nfcTagUsageCounts = remember(allModes, mode.id) {
        val counts = mutableMapOf<String, Int>()
        allModes.filter { it.id != mode.id }.forEach { m ->
            m.effectiveNfcTagIds.forEach { tagId ->
                counts[tagId] = (counts[tagId] ?: 0) + 1
            }
        }
        counts
    }

    val draft = mode.copy(
        nfcTagId = null, nfcTagIds = selectedNfcTagIds.toList(),
        tagUnlockLimits = tagUnlockLimits, tapToToggle = tapToToggle,
        blockMode = blockMode, blockedApps = selectedApps.toList(), intention = intention.trim(),
        gentle = gentle && blockMode == BlockMode.BLOCK_SELECTED
    )
    // A tag with no explicit limit inherits the wildcard cap, even when
    // the wildcard is no longer selected. Use the same rule as NFC dispatch.
    val hasPermanentUnlockWay = selectedNfcTagIds.any { draft.getLimitForTag(it) == null }
    val toggleIssue = when (PuckEligibility.issue(draft, allModes, availableNfcTags, isScheduled)) {
        PuckEligibility.Issue.SCHEDULED -> R.string.tg_toggle_scheduled
        PuckEligibility.Issue.PICK_ONE_REGISTERED_TAG -> R.string.tg_toggle_pick_one
        PuckEligibility.Issue.SHARED_TAG -> R.string.tg_toggle_shared
        PuckEligibility.Issue.TIMED_UNLOCK -> R.string.tg_toggle_limit
        null -> null
    }

    Box(modifier = Modifier.fillMaxSize().background(Night).windowInsetsPadding(WindowInsets.systemBars)) {
        Column(Modifier.align(Alignment.TopCenter).widthIn(max = 560.dp).fillMaxSize()) {
            // Top bar. Smaller than the other screens' 24sp because mode
            // names can be long.
            ScreenHeader(
                title = mode.name,
                onBack = onBack,
                titleFontSize = 18.sp
            ) {
                // FIX #5: Disable SAVE when no apps selected
                Button(
                    onClick = {
                        if (!hasPermanentUnlockWay) {
                            showPermanentUnlockWarning = true
                        } else {
                            onSave(draft)
                        }
                    },
                    enabled = selectedApps.isNotEmpty() && toggleIssue == null,
                    modifier = Modifier.testTag(TestTags.ModeEditor.SAVE).heightIn(min = 48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Lime,
                        contentColor = Night,
                        disabledContainerColor = GuardianTheme.ButtonDisabledContainer,
                        disabledContentColor = GuardianTheme.ButtonDisabledText
                    ),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(actionLabel(R.string.modes_save), fontWeight = FontWeight.Bold)
                }
            }

            LazyColumn(
                Modifier.weight(1f).imePadding().testTag(TestTags.ModeEditor.LIST),
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item("app-policy") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(20.dp))
                                .selectableGroup().padding(5.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            for (option in listOf(BlockMode.BLOCK_SELECTED, BlockMode.ALLOW_SELECTED)) {
                                val chosen = blockMode == option
                                val label = if (option == BlockMode.BLOCK_SELECTED) R.string.modes_block else R.string.modes_allow_only
                                Box(
                                    Modifier.weight(1f).heightIn(min = 48.dp)
                                        .background(if (chosen) Lime else Panel, RoundedCornerShape(16.dp))
                                        .selectable(selected = chosen, role = Role.RadioButton, onClick = { blockMode = option })
                                        .padding(8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(actionLabel(label), color = if (chosen) Night else Cream, fontSize = 15.sp,
                                        lineHeight = 20.sp, textAlign = TextAlign.Center, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        Text(
                            stringResource(if (blockMode == BlockMode.BLOCK_SELECTED) R.string.mode_block_explainer
                                else R.string.mode_allow_explainer),
                            color = Fog, fontSize = 15.sp, lineHeight = 20.sp,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                        )
                    }
                }
                item("focus-options") {
                    ModeFocusOptions(
                        blockMode = blockMode, intention = intention, gentle = draft.gentle,
                        expanded = focusExpanded, onExpand = { focusExpanded = !focusExpanded },
                        onIntention = { intention = it }, onGentle = { gentle = it }
                    )
                }
                item("nfc-pairing") {
                    Column {
                        // NFC Tag Selector
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(22.dp),
                            color = Panel
                        ) {
                            Column(Modifier.padding(16.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Nfc,
                                        contentDescription = null,
                                        tint = GuardianTheme.IconPrimary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Text(
                                        stringResource(R.string.modes_nfc_tag_lock),
                                        fontWeight = FontWeight.Bold, fontSize = 14.sp, color = Cream,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (!tapToToggle) Text(
                                        actionLabel(R.string.modes_optional), fontSize = 13.sp, color = Fog
                                    )
                                }

                                Spacer(Modifier.height(12.dp))

                                Row(
                                    modifier = Modifier.fillMaxWidth().testTag(TestTags.ModeEditor.TAP_TO_TOGGLE).toggleable(
                                        value = tapToToggle,
                                        role = Role.Switch,
                                        onValueChange = { enabled ->
                                            if (enabled) selectedNfcTagIds = selectedNfcTagIds - "ANY"
                                            tapToToggle = enabled
                                        }
                                    ),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Text(
                                        stringResource(R.string.touch_grass_toggle),
                                        color = Cream, fontWeight = FontWeight.Bold,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Switch(
                                        checked = tapToToggle, onCheckedChange = null,
                                        colors = SwitchDefaults.colors(
                                            checkedThumbColor = Night, checkedTrackColor = Lime,
                                            uncheckedThumbColor = Fog, uncheckedTrackColor = Moss,
                                            uncheckedBorderColor = Fog
                                        )
                                    )
                                }
                                Text(
                                    stringResource(if (tapToToggle) R.string.touch_grass_toggle_help else R.string.tg_unlock_only_help),
                                    fontSize = 14.sp, lineHeight = 19.sp, color = Fog
                                )
                                Spacer(Modifier.height(12.dp))

                                toggleIssue?.let { issue ->
                                    Text(stringResource(issue), fontSize = 14.sp, lineHeight = 19.sp,
                                        color = GuardianTheme.Warning)
                                    Spacer(Modifier.height(8.dp))
                                }
                                Column(
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    // "Any other tag" option (ID is now "ANY")
                                    if (!tapToToggle) {
                                        val isAnySelected = selectedNfcTagIds.contains("ANY")
                                        TagLimitItem(
                                            name = stringResource(R.string.modes_any_other_nfc_tag),
                                            tagId = "ANY",
                                            isSelected = isAnySelected,
                                            limitMinutes = tagUnlockLimits["ANY"],
                                            onToggle = {
                                                selectedNfcTagIds = if (isAnySelected) {
                                                    selectedNfcTagIds - "ANY"
                                                } else {
                                                    selectedNfcTagIds + "ANY"
                                                }
                                            },
                                            onConfigureLimit = { tagToConfigureLimit = "ANY" }
                                        )

                                    }

                                    // Available tags — multi-select
                                    availableNfcTags.forEach { tag ->
                                        val usageCount = nfcTagUsageCounts[tag.id] ?: 0  // FIX #8
                                        val isSelected = selectedNfcTagIds.contains(tag.id)

                                        TagLimitItem(
                                            name = tag.name,
                                            isSelected = isSelected,
                                            limitMinutes = draft.getLimitForTag(tag.id),
                                            tagId = tag.id,
                                            usageCount = usageCount,
                                            onToggle = {
                                                selectedNfcTagIds = when {
                                                    isSelected -> selectedNfcTagIds - tag.id
                                                    tapToToggle -> setOf(tag.id)
                                                    else -> selectedNfcTagIds + tag.id
                                                }
                                            },
                                            onConfigureLimit = { tagToConfigureLimit = tag.id }
                                        )
                                    }
                                }

                                if (canRegisterTags) {
                                    Spacer(Modifier.height(8.dp))
                                    TextButton(
                                        onClick = {
                                            pendingTagId = null
                                            showTagRegistration = true
                                        },
                                        modifier = Modifier.testTag(TestTags.ModeEditor.REGISTER_TAG)
                                    ) {
                                        Icon(
                                            Icons.Default.Nfc,
                                            contentDescription = null,
                                            tint = GuardianTheme.IconPrimary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            stringResource(if (tapToToggle) R.string.tg_pair_for_mode else R.string.modes_register_new_tag),
                                            fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = Lime
                                        )
                                    }
                                }
                            }
                        }

                    }
                }
                item("app-search") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = searchQuery, onValueChange = { searchQuery = it }, singleLine = true,
                            label = { Text(stringResource(R.string.tg_find_apps)) },
                            leadingIcon = { Icon(Icons.Default.Search, null, tint = Lime) },
                            trailingIcon = {
                                if (searchQuery.isNotEmpty()) {
                                    IconButton(onClick = { searchQuery = "" }) {
                                        Icon(Icons.Default.Close, stringResource(R.string.tg_clear_search))
                                    }
                                }
                            },
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.fillMaxWidth().testTag(TestTags.ModeEditor.SEARCH)
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.selectableGroup()) {
                            for (only in listOf(false, true)) {
                                val chosen = selectedOnly == only
                                val text = if (only) stringResource(R.string.mode_selected_filter, selectedApps.size)
                                    else stringResource(R.string.mode_all_filter)
                                Box(
                                    Modifier.weight(1f).heightIn(min = 48.dp)
                                        .background(if (chosen) Moss else Night, RoundedCornerShape(14.dp))
                                        .selectable(chosen, role = Role.Tab, onClick = { selectedOnly = only })
                                        .padding(8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(text, fontSize = 14.sp, lineHeight = 18.sp,
                                        color = if (chosen) Lime else Fog, textAlign = TextAlign.Center, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        if (selectedApps.isEmpty() && !selectedOnly) {
                            Text(stringResource(R.string.modes_select_at_least_one_app),
                                color = GuardianTheme.Warning, fontSize = 14.sp, lineHeight = 19.sp)
                        }
                    }
                }
                if (isLoading) {
                    item("loading") { Text(stringResource(R.string.tg_loading_apps), color = Fog) }
                } else {
                    if (filteredApps.isEmpty() && missingApps.isEmpty()) {
                        item("no-results") {
                            val message = if (selectedOnly && selectedApps.isEmpty()) R.string.mode_no_selected else R.string.mode_no_results
                            Text(stringResource(message), color = Fog, modifier = Modifier.padding(vertical = 16.dp))
                        }
                    }
                    items(filteredApps, key = { "app:" + it.packageName }) { app ->
                        val pkg = app.packageName
                        AppItem(app, pkg in selectedApps) {
                            selectedApps = if (pkg in selectedApps) selectedApps - pkg else selectedApps + pkg
                        }
                    }
                    items(missingApps, key = { "missing:$it" }) { pkg ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 56.dp)
                                .background(Panel, RoundedCornerShape(16.dp)).padding(start = 16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(pkg, color = Cream, fontSize = 14.sp)
                                Text(stringResource(R.string.mode_unavailable), color = Fog, fontSize = 13.sp)
                            }
                            IconButton(
                                onClick = { selectedApps = selectedApps - pkg },
                                modifier = Modifier.testTag("mode:remove:$pkg")
                            ) {
                                Icon(Icons.Default.Close, actionLabel(R.string.modes_delete), tint = Fog)
                            }
                        }
                    }
                }
            }
        }
    }

    // Tag limit configuration dialog
    if (showTagRegistration && canRegisterTags) {
        NfcTagRegistrationDialog(
            scannedTagId = pendingTagId,
            existingTagIds = availableNfcTags.map { it.id }.toSet(),
            existingNames = availableNfcTags.map { it.name },
            onDismiss = {
                showTagRegistration = false
                pendingTagId = null
            },
            onSave = { tagId, name ->
                if (onRegisterTag(tagId, name)) {
                    // Select a newly registered tag immediately.
                    selectedNfcTagIds = if (tapToToggle) setOf(tagId) else selectedNfcTagIds + tagId
                }
                showTagRegistration = false
                pendingTagId = null
            }
        )
    }

    tagToConfigureLimit?.let { tagId ->
        TagLimitConfigDialog(
            currentLimit = draft.getLimitForTag(tagId),
            onDismiss = { tagToConfigureLimit = null },
            onConfirm = { limit ->
                tagUnlockLimits = tagUnlockLimits + (tagId to limit)
                tagToConfigureLimit = null
            }
        )
    }

    if (showPermanentUnlockWarning) {
        AlertDialog(
            onDismissRequest = { showPermanentUnlockWarning = false },
            containerColor = GuardianTheme.BackgroundSurface,
            tonalElevation = 0.dp,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.border(
                width = GuardianTheme.DialogBorderWidth,
                color = GuardianTheme.DialogBorderWarning,
                shape = RoundedCornerShape(14.dp)
            ),
            title = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.Warning, null, tint = GuardianTheme.Warning)
                    Text(
                        stringResource(R.string.modes_no_permanent_unlock),
                        fontWeight = FontWeight.Black,
                        letterSpacing = 2.sp,
                        fontSize = 14.sp
                    )
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Surface(
                        color = GuardianTheme.WarningBackground,
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text(
                            stringResource(R.string.modes_danger_all_selected_nfc_tags),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = GuardianTheme.Warning,
                            letterSpacing = 0.5.sp,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                    Text(
                        stringResource(R.string.modes_you_will_only_be_able),
                        fontSize = 11.sp,
                        color = GuardianTheme.TextSecondary,
                        letterSpacing = 0.5.sp
                    )
                }
            },
            confirmButton = {
                Button(
                    modifier = Modifier.testTag(TestTags.ModeEditor.NO_PERMANENT_SAVE_ANYWAY),
                    onClick = {
                        showPermanentUnlockWarning = false
                        onSave(draft)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = GuardianTheme.Warning,
                        contentColor = Color.Black
                    ),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(stringResource(R.string.modes_save_anyway), fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                }
            },
            dismissButton = {
                TextButton(onClick = { showPermanentUnlockWarning = false }) {
                    Text(stringResource(R.string.home_cancel), color = GuardianTheme.TextSecondary, letterSpacing = 1.sp)
                }
            },
        )
    }
}

@Composable
fun TagLimitItem(
    name: String,
    isSelected: Boolean,
    limitMinutes: Long?,
    tagId: String,
    usageCount: Int = 0,
    onToggle: () -> Unit,
    onConfigureLimit: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (isSelected) Lime else Night,
        modifier = Modifier.fillMaxWidth()
    ) {
        // The limit chip drops under the name on a narrow screen instead of
        // squeezing "ANY OTHER NFC TAG" to one word per line.
        AdaptiveRow(
            modifier = Modifier.fillMaxWidth(),
            minMainWidth = 160.dp,
            spacing = 0.dp,
            stackedIndent = 0.dp,
            main = {
                // Left part: Check + Name (Toggles selection)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(TestTags.ModeEditor.tagRow(tagId))
                        .toggleable(value = isSelected, role = Role.Checkbox, onValueChange = { onToggle() })
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        if (isSelected) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank,
                        contentDescription = null,
                        tint = if (isSelected) Night else Cream,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            name,
                            fontSize = 14.sp, lineHeight = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (isSelected) Night else Cream,
                            letterSpacing = 1.sp
                        )
                        if (usageCount > 0) {
                            Text(
                                pluralStringResource(R.plurals.editor_used_by_other_modes, usageCount, usageCount),
                                fontSize = 12.sp,
                                color = if (isSelected) GuardianTheme.HighlightAccentEmphasized else GuardianTheme.HighlightAccent,
                                letterSpacing = 0.5.sp
                            )
                        }
                    }
                }
            },
            trailing = {
                // Right part: Duration (Configure max limit)
                Surface(
                    onClick = onConfigureLimit,
                    modifier = Modifier.heightIn(min = 48.dp).testTag(TestTags.ModeEditor.tagLimit(tagId)),
                    color = Moss,
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            Icons.Default.Timer,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = Color.White
                        )
                        Text(
                            if (limitMinutes == null) stringResource(R.string.modes_permanent) else formatDuration(limitMinutes),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            letterSpacing = 1.sp
                        )
                    }
                }
            }
        )
    }
}

@Composable
fun TagLimitConfigDialog(
    currentLimit: Long?,
    onDismiss: () -> Unit,
    onConfirm: (Long?) -> Unit
) {
    var selectedOption by remember { mutableIntStateOf(if (currentLimit == null) 0 else 1) } // 0 = permanent, 1 = timed
    var timedHours by remember { mutableStateOf(currentLimit?.let { (it / 60).toString() } ?: "0") }
    var timedMinutes by remember { mutableStateOf(currentLimit?.let { (it % 60).toString() } ?: "15") }

    val totalMinutes = run {
        val h = timedHours.toLongOrNull() ?: 0L
        val m = timedMinutes.toLongOrNull() ?: 0L
        h * 60 + m
    }

    GuardianDialog(
        title = stringResource(R.string.modes_max_unlock),
        detail = stringResource(R.string.modes_caps_how_long_a_tap),
        confirmLabel = stringResource(R.string.home_apply),
        onConfirm = { onConfirm(if (selectedOption == 0) null else totalMinutes) },
        confirmEnabled = selectedOption == 0 || totalMinutes > 0,
        confirmModifier = Modifier.testTag(TestTags.ModeEditor.LIMIT_APPLY),
        dismissLabel = stringResource(R.string.home_cancel),
        onDismiss = onDismiss,
        dismissModifier = Modifier.testTag(TestTags.ModeEditor.LIMIT_CANCEL)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SelectableOption(
                label = stringResource(R.string.modes_permanent),
                selected = selectedOption == 0,
                onSelect = { selectedOption = 0 },
                modifier = Modifier.testTag(TestTags.ModeEditor.LIMIT_PERMANENT)
            )

            SelectableOption(
                label = stringResource(R.string.modes_time_limit),
                selected = selectedOption == 1,
                onSelect = { selectedOption = 1 },
                modifier = Modifier.testTag(TestTags.ModeEditor.LIMIT_TIMED)
            ) {
                Spacer(Modifier.height(12.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    LimitField(
                        value = timedHours,
                        onValueChange = { timedHours = it.filter { c -> c.isDigit() }.take(2) },
                        label = stringResource(R.string.modes_hours),
                        modifier = Modifier.weight(1f).testTag(TestTags.ModeEditor.LIMIT_HOURS)
                    )
                    LimitField(
                        value = timedMinutes,
                        onValueChange = { timedMinutes = it.filter { c -> c.isDigit() }.take(3) },
                        label = stringResource(R.string.modes_minutes),
                        modifier = Modifier.weight(1f).testTag(TestTags.ModeEditor.LIMIT_MINUTES)
                    )
                }
            }
        }
    }
}

/** An hours/minutes field, drawn for the light surface of a selected option. */
@Composable
private fun LimitField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { FitText(label, style = GuardianType.Meta, maxLines = 1) },
        modifier = modifier,
        singleLine = true,
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = Color.Black,
            unfocusedBorderColor = GuardianTheme.OnLightSurfaceBorder,
            focusedTextColor = Color.Black,
            unfocusedTextColor = Color.Black,
            focusedLabelColor = Color.Black,
            cursorColor = Color.Black
        ),
        shape = RoundedCornerShape(14.dp)
    )
}

@Composable
fun AppItem(app: AppInfo, isSelected: Boolean, onToggle: () -> Unit) {
    val imageBitmap = remember(app.packageName) { app.icon.asImageBitmap() }

    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp)
            .background(if (isSelected) Moss else Panel, RoundedCornerShape(18.dp))
            .testTag(TestTags.ModeEditor.appRow(app.packageName))
            .toggleable(value = isSelected, role = Role.Checkbox, onValueChange = { onToggle() })
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Image(bitmap = imageBitmap, contentDescription = null, modifier = Modifier.size(32.dp))
        Text(app.appName, fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium,
            color = Cream, modifier = Modifier.weight(1f))
        Checkbox(isSelected, onCheckedChange = null,
            colors = CheckboxDefaults.colors(checkedColor = Lime, checkmarkColor = Night, uncheckedColor = Fog))
    }
}

data class AppInfo(
    val appName: String,
    val packageName: String,
    val icon: Bitmap
)

fun loadInstalledApps(context: Context): List<AppInfo> {
    return try {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }

        val flags = android.content.pm.PackageManager.MATCH_ALL

        val resolveInfos = pm.queryIntentActivities(intent, flags)

        val apps = resolveInfos.mapNotNull { resolveInfo ->
            try {
                val packageName = resolveInfo.activityInfo?.packageName ?: return@mapNotNull null

                // Filter out critical system apps - they should never be selectable
                if (packageName == context.packageName || packageName in CRITICAL_SYSTEM_APPS) {
                    return@mapNotNull null
                }

                val appName = resolveInfo.loadLabel(pm)?.toString() ?: packageName
                val drawable = resolveInfo.loadIcon(pm)
                val bitmap = drawable.toBitmap(96, 96)
                AppInfo(appName, packageName, bitmap)
            } catch (e: Exception) {
                null
            }
        }.distinctBy { it.packageName }

        apps
    } catch (e: Exception) {
        emptyList()
    }
}

fun Drawable.toBitmap(width: Int = intrinsicWidth, height: Int = intrinsicHeight): Bitmap {
    if (this is BitmapDrawable && bitmap != null) {
        return bitmap.scale(width, height, filter = true)
    }
    val w = if (width > 0) width else 1
    val h = if (height > 0) height else 1
    val bitmap = createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    setBounds(0, 0, w, h)
    draw(canvas)
    return bitmap
}
