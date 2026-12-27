package com.andebugulin.nfcguard.ui.modes

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.ui.GuardianTheme
import com.andebugulin.nfcguard.ui.TestTags
import com.andebugulin.nfcguard.ui.components.FitText

/** Keep raw text while editing so empty fields and overflowing minutes are preserved. */
internal data class DurationInput(val hours: String, val minutes: String) {
    constructor(total: Long) : this((total / 60).toString(), (total % 60).toString())

    val minutePart: Long get() = minutes.toLongOrNull() ?: 0L
    val totalMinutes: Long get() = (hours.toLongOrNull() ?: 0L) * 60 + minutePart

    fun cappedAt(limit: Long?): Long = if (limit == null) totalMinutes else minOf(totalMinutes, limit)
}

internal enum class DurationPurpose(private val presets: List<Long>) {
    ACTIVATION(listOf(15L, 30L, 60L, 120L)),
    UNLOCK(listOf(5L, 15L, 30L, 60L));

    fun presetsUpTo(limit: Long?) = presets.filter { limit == null || it <= limit }

    // Activation rejects the whole edit. Unlock accepts pasted digits up to each field's limit.
    fun acceptedEdit(text: String, hours: Boolean): String? = when (this) {
        ACTIVATION -> text.takeIf { it.length <= 3 && it.all(Char::isDigit) }
        UNLOCK -> text.filter(Char::isDigit).take(if (hours) 2 else 3)
    }
}

@Composable
internal fun DurationFields(
    purpose: DurationPurpose,
    value: DurationInput,
    limit: Long? = null,
    onChange: (DurationInput) -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        purpose.presetsUpTo(limit).forEach { minutes ->
            val preset = DurationInput(minutes)
            val selected = value == preset
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = if (selected) Color.Black else Color(0xFFEEEEEE),
                onClick = { onChange(preset) }
            ) {
                Text(
                    if (minutes % 60 == 0L) "${minutes / 60}H" else "${minutes}M",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (selected) Color.White else Color.Black,
                    letterSpacing = 1.sp,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
        }
    }

    Spacer(Modifier.height(8.dp))
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        DurationField(purpose, value.hours, hours = true) { onChange(value.copy(hours = it)) }
        if (purpose == DurationPurpose.ACTIVATION) {
            Text(":", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = GuardianTheme.OnLightSurfaceSecondaryText)
        }
        DurationField(purpose, value.minutes, hours = false) { onChange(value.copy(minutes = it)) }
    }
}

@Composable
private fun RowScope.DurationField(
    purpose: DurationPurpose,
    value: String,
    hours: Boolean,
    onChange: (String) -> Unit
) {
    val unlock = purpose == DurationPurpose.UNLOCK
    OutlinedTextField(
        value = value,
        onValueChange = { purpose.acceptedEdit(it, hours)?.let(onChange) },
        label = {
            FitText(
                stringResource(if (hours) R.string.modes_hours else R.string.modes_minutes),
                style = TextStyle(fontSize = if (unlock) 9.sp else 8.sp, letterSpacing = 1.sp),
                maxLines = 1
            )
        },
        placeholder = if (unlock) null else {
            @Composable { Text(if (hours) "0" else "30", fontSize = 11.sp) }
        },
        modifier = if (unlock) {
            Modifier.weight(1f).testTag(if (hours) TestTags.Unlock.HOURS else TestTags.Unlock.MINUTES)
        } else Modifier.width(if (hours) 72.dp else 80.dp),
        singleLine = true,
        shape = RoundedCornerShape(16.dp),
        colors = if (unlock) {
            OutlinedTextFieldDefaults.colors(
                focusedBorderColor = Color.Black,
                unfocusedBorderColor = GuardianTheme.OnLightSurfaceBorder,
                focusedTextColor = Color.Black,
                unfocusedTextColor = Color.Black,
                focusedLabelColor = Color.Black,
                cursorColor = Color.Black
            )
        } else {
            TextFieldDefaults.colors(
                focusedContainerColor = Color.White,
                unfocusedContainerColor = Color(0xFFF0F0F0),
                focusedIndicatorColor = Color.Black,
                unfocusedIndicatorColor = GuardianTheme.OnLightSurfaceBorder,
                cursorColor = Color.Black,
                focusedTextColor = Color.Black,
                unfocusedTextColor = Color.Black,
                focusedLabelColor = GuardianTheme.OnLightSurfaceSecondaryText,
                unfocusedLabelColor = GuardianTheme.TextSecondary
            )
        }
    )
}
