package com.andebugulin.nfcguard.ui.components

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.andebugulin.nfcguard.ui.GuardianTheme

/** Emphasis levels, mapped to the existing button tokens. */
enum class ButtonKind {
    /** Lime on dark green. The one action the screen wants you to take. */
    Primary,

    /** Outlined. Present, but not competing with [Primary]. */
    Secondary,

    /** Red. Deletes something. */
    Destructive
}

/** A 48dp minimum target that grows with the full, user-scaled label. */
@Composable
fun GuardianButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: ButtonKind = ButtonKind.Primary,
    enabled: Boolean = true
) {
    val shape = RoundedCornerShape(16.dp)
    val labelStyle = GuardianType.Label.copy(fontSize = 14.sp, lineHeight = 20.sp)
    val padding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)

    if (kind == ButtonKind.Secondary) {
        OutlinedButton(
            onClick = onClick,
            enabled = enabled,
            modifier = modifier.heightIn(min = 48.dp),
            shape = shape,
            contentPadding = padding,
            border = BorderStroke(1.dp, SolidColor(GuardianTheme.BorderUnfocused)),
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = GuardianTheme.TextPrimary,
                disabledContentColor = GuardianTheme.ButtonDisabledText
            )
        ) {
            Text(label, style = labelStyle, textAlign = TextAlign.Center)
        }
        return
    }

    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp),
        shape = shape,
        contentPadding = padding,
        colors = ButtonDefaults.buttonColors(
            containerColor = when (kind) {
                ButtonKind.Destructive -> GuardianTheme.Error
                else -> GuardianTheme.ButtonPrimary
            },
            contentColor = when (kind) {
                ButtonKind.Destructive -> GuardianTheme.TextPrimary
                else -> GuardianTheme.ButtonPrimaryText
            },
            disabledContainerColor = GuardianTheme.ButtonDisabledContainer,
            disabledContentColor = GuardianTheme.ButtonDisabledText
        )
    ) {
        Text(label, style = labelStyle, textAlign = TextAlign.Center)
    }
}
