package com.andebugulin.nfcguard.ui.modes

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Spa
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.andebugulin.nfcguard.BlockMode
import com.andebugulin.nfcguard.Mode
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.ui.GrassPalette.Cream
import com.andebugulin.nfcguard.ui.GrassPalette.Fog
import com.andebugulin.nfcguard.ui.GrassPalette.Lime
import com.andebugulin.nfcguard.ui.GrassPalette.Line
import com.andebugulin.nfcguard.ui.GrassPalette.Moss
import com.andebugulin.nfcguard.ui.GrassPalette.Night
import com.andebugulin.nfcguard.ui.GrassPalette.Panel

/** A private note and the choice to allow a deliberate visit are independent. */
@Composable
internal fun ModeFocusOptions(
    blockMode: BlockMode,
    intention: String,
    gentle: Boolean,
    expanded: Boolean,
    onExpand: () -> Unit,
    onIntention: (String) -> Unit,
    onGentle: (Boolean) -> Unit
) {
    val canPause = blockMode == BlockMode.BLOCK_SELECTED
    val focus = LocalFocusManager.current
    val summary = when {
        canPause && gentle -> R.string.mode_gentle_summary
        intention.isNotBlank() -> R.string.mode_focus_note_added
        canPause -> R.string.mode_focus_default
        else -> R.string.mode_focus_allow
    }
    val clickLabel = stringResource(if (expanded) R.string.mode_focus_collapse else R.string.mode_focus_expand)
    Surface(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), color = Panel) {
        Column {
            Row(
                Modifier.fillMaxWidth().testTag("mode:focus-options")
                    .clickable(role = Role.Button, onClickLabel = clickLabel, onClick = onExpand)
                    .heightIn(min = 56.dp).padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Spa, null, Modifier.size(22.dp), tint = Lime)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(stringResource(R.string.mode_focus_options), color = Cream, fontWeight = FontWeight.Bold,
                        fontSize = 16.sp, lineHeight = 21.sp)
                    if (!expanded) Text(stringResource(summary), color = Fog, fontSize = 14.sp, lineHeight = 19.sp)
                }
                Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null, tint = Fog)
            }
            if (expanded) {
                Column(
                    Modifier.padding(start = 16.dp, end = 16.dp, bottom = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = intention, onValueChange = { onIntention(Mode.intentionDraft(it)) },
                        label = { Text(stringResource(R.string.mode_intention_label)) },
                        placeholder = { Text(stringResource(R.string.mode_intention_hint)) },
                        modifier = Modifier.fillMaxWidth().testTag("mode:intention"),
                        minLines = 2, maxLines = 4, shape = RoundedCornerShape(16.dp),
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = Night, unfocusedContainerColor = Night,
                            focusedLabelColor = Lime, unfocusedLabelColor = Fog,
                            focusedTextColor = Cream, unfocusedTextColor = Cream,
                            focusedPlaceholderColor = Fog, unfocusedPlaceholderColor = Fog,
                            focusedBorderColor = Lime, unfocusedBorderColor = Line, cursorColor = Lime
                        )
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(stringResource(R.string.mode_intention_privacy), color = Fog,
                            fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.weight(1f))
                        Text(stringResource(R.string.mode_intention_limit,
                            intention.codePointCount(0, intention.length), Mode.MAX_INTENTION_LENGTH),
                            color = Fog, fontSize = 13.sp, lineHeight = 18.sp)
                    }
                    HorizontalDivider(color = Line)
                    if (canPause) {
                        Row(
                            Modifier.fillMaxWidth().testTag("mode:gentle")
                                .toggleable(gentle, role = Role.Switch, onValueChange = onGentle)
                                .heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(stringResource(R.string.mode_gentle), color = Cream, fontWeight = FontWeight.Bold,
                                fontSize = 17.sp, lineHeight = 22.sp, modifier = Modifier.weight(1f))
                            Switch(
                                checked = gentle, onCheckedChange = null,
                                colors = SwitchDefaults.colors(checkedThumbColor = Night, checkedTrackColor = Lime,
                                    uncheckedThumbColor = Fog, uncheckedTrackColor = Moss, uncheckedBorderColor = Fog)
                            )
                        }
                        Text(stringResource(R.string.mode_gentle_hint), color = if (gentle) Lime else Fog,
                            fontSize = 15.sp, lineHeight = 20.sp)
                        if (gentle) {
                            Text(stringResource(R.string.mode_gentle_details), color = Fog, fontSize = 14.sp, lineHeight = 19.sp)
                            Text(stringResource(R.string.mode_gentle_access), color = Fog, fontSize = 14.sp, lineHeight = 19.sp)
                        }
                    } else {
                        Text(stringResource(R.string.mode_gentle_unavailable), color = Fog, fontSize = 14.sp, lineHeight = 19.sp)
                    }
                }
            }
        }
    }
}
