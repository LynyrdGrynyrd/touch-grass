package com.andebugulin.nfcguard.ui.stats

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.WbTwilight
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.WeeklyReflection
import com.andebugulin.nfcguard.ui.GrassPalette.Amber
import com.andebugulin.nfcguard.ui.GrassPalette.Cream
import com.andebugulin.nfcguard.ui.GrassPalette.Fog
import com.andebugulin.nfcguard.ui.GrassPalette.Moss
import com.andebugulin.nfcguard.ui.GrassPalette.Panel
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.TextStyle

/** No input or journal. The only saved UI state is whether to show the question. */
@Composable
internal fun WeeklyReflectionCard(insight: WeeklyReflection, weekStart: LocalDate) {
    var expanded by rememberSaveable(weekStart) { mutableStateOf(false) }
    val state = stringResource(if (expanded) R.string.reflection_expanded else R.string.reflection_collapsed)
    val action = stringResource(if (expanded) R.string.reflection_hide else R.string.reflection_show)
    val locale = LocalConfiguration.current.locales[0]
    fun DayOfWeek.label() = getDisplayName(TextStyle.FULL, locale)
    val observation = when (insight) {
        WeeklyReflection.NoAttempts -> stringResource(R.string.reflection_no_attempts)
        is WeeklyReflection.OneDay -> pluralStringResource(R.plurals.reflection_one_day, insight.count,
            insight.day.label(), insight.count)
        is WeeklyReflection.Peak -> pluralStringResource(R.plurals.reflection_peak, insight.total,
            insight.count, insight.total, insight.day.label())
        is WeeklyReflection.PairOfDays -> pluralStringResource(R.plurals.reflection_tie, insight.each,
            insight.first.label(), insight.second.label(), insight.each)
        is WeeklyReflection.Spread -> pluralStringResource(R.plurals.reflection_spread, insight.days, insight.days)
    }

    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp))
        .background(Brush.horizontalGradient(listOf(Moss, Panel)))) {
        Row(
            Modifier.fillMaxWidth().testTag("stats_reflection").semantics { stateDescription = state }
                .clickable(role = Role.Button, onClickLabel = action) { expanded = !expanded }
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Icon(Icons.Default.WbTwilight, contentDescription = null, tint = Amber, modifier = Modifier.size(19.dp))
                    Text(stringResource(R.string.reflection_title), color = Amber, fontSize = 14.sp,
                        lineHeight = 18.sp, fontWeight = FontWeight.SemiBold)
                }
                Text(observation, color = Cream, fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium)
            }
            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = null, tint = Fog)
        }
        AnimatedVisibility(visible = expanded) {
            val question = when (insight) {
                WeeklyReflection.NoAttempts -> stringResource(R.string.reflection_ask_empty)
                is WeeklyReflection.OneDay -> stringResource(R.string.reflection_ask_one_day)
                is WeeklyReflection.Peak -> stringResource(R.string.reflection_ask_peak, insight.day.label())
                is WeeklyReflection.PairOfDays -> stringResource(R.string.reflection_ask_tie)
                is WeeklyReflection.Spread -> stringResource(R.string.reflection_ask_spread)
            }
            Text(question, color = Fog, fontSize = 16.sp, lineHeight = 22.sp, modifier = Modifier
                .padding(start = 18.dp, end = 18.dp, bottom = 18.dp).testTag("stats_question")
                .semantics { liveRegion = LiveRegionMode.Polite })
        }
    }
}
