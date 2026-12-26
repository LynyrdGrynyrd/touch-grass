package com.andebugulin.nfcguard.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.ui.GuardianTheme

/** Shared, accessible back action with room for a two-line title and trailing actions. */
@Composable
fun ScreenHeader(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    titleFontSize: TextUnit = GuardianType.ScreenTitle.fontSize,
    fillTitleWidth: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    backLabel: String = stringResource(R.string.tg_back),
    actions: @Composable RowScope.() -> Unit = {}
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(contentPadding),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onBack) {
            Box(
                Modifier.size(40.dp).background(GuardianTheme.BackgroundSurface, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, backLabel, tint = GuardianTheme.IconPrimary)
            }
        }
        FitText(
            title,
            style = GuardianType.ScreenTitle.copy(fontSize = titleFontSize, letterSpacing = 0.sp),
            color = GuardianTheme.TextPrimary,
            maxLines = 2,
            modifier = Modifier.weight(1f, fill = fillTitleWidth).semantics { heading() }
        )
        actions()
    }
}
