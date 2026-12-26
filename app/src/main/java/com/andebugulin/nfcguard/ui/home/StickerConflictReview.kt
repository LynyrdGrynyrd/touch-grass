package com.andebugulin.nfcguard.ui.home

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.andebugulin.nfcguard.Mode
import com.andebugulin.nfcguard.NfcTag
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.ui.GrassPalette.Amber
import com.andebugulin.nfcguard.ui.GrassPalette.Cream
import com.andebugulin.nfcguard.ui.GrassPalette.Fog
import com.andebugulin.nfcguard.ui.GrassPalette.Lime
import com.andebugulin.nfcguard.ui.GrassPalette.Moss
import com.andebugulin.nfcguard.ui.GrassPalette.Night

@Composable
internal fun StickerConflictReview(review: StickerImport, keep: Boolean, onKeep: (Boolean) -> Unit) {
    val any = stringResource(R.string.sticker_import_any)
    val missing = stringResource(R.string.sticker_import_missing)
    fun labels(mode: Mode, tags: Map<String, NfcTag>): String {
        val ids = mode.effectiveNfcTagIds
        if (ids.isEmpty() || "ANY" in ids) return any
        return ids.joinToString { tags[it]?.name?.ifBlank { missing } ?: missing }
    }
    var expanded by remember(review) { mutableStateOf(false) }
    Surface(Modifier.fillMaxWidth(), color = Moss, shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.sticker_import_title), color = Amber,
                fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
            for (change in if (expanded) review.changes else review.changes.take(3)) {
                HorizontalDivider(color = Fog.copy(alpha = .25f))
                Column(Modifier.semantics(mergeDescendants = true) {}) {
                    Text(change.local.name, color = Cream, fontWeight = FontWeight.Bold)
                    val local = labels(change.local, review.localTags)
                    val file = labels(change.file, review.fileTags)
                    Text(stringResource(R.string.sticker_import_here, local), color = Fog)
                    Text(stringResource(R.string.sticker_import_file, file), color = Fog)
                    if (local == file && change.linksChanged)
                        Text(stringResource(R.string.sticker_import_same_name), color = Amber)
                    if (change.limitsChanged)
                        Text(stringResource(R.string.sticker_import_limits), color = Amber)
                    if (change.toggleChanged)
                        Text(stringResource(R.string.sticker_import_toggle), color = Amber)
                }
            }
            if (!expanded && review.changes.size > 3)
                TextButton(onClick = { expanded = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.sticker_import_all, review.changes.size), color = Lime)
                }
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("backup:keep")
                .toggleable(keep, role = Role.Checkbox, onValueChange = onKeep),
                verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = keep, onCheckedChange = null,
                    colors = CheckboxDefaults.colors(checkedColor = Lime, checkmarkColor = Night, uncheckedColor = Cream))
                Spacer(Modifier.width(10.dp))
                Text(stringResource(R.string.sticker_import_keep), color = Cream, fontWeight = FontWeight.Bold)
            }
            Text(stringResource(if (keep) R.string.sticker_import_local_note else R.string.sticker_import_file_note),
                color = if (keep) Fog else Amber, fontSize = 14.sp, lineHeight = 20.sp)
        }
    }
}
