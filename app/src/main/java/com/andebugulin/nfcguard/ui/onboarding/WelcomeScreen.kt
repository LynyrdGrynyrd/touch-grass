package com.andebugulin.nfcguard.ui.onboarding

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.ui.GrassPalette
import com.andebugulin.nfcguard.ui.puck.PuckButton
import com.andebugulin.nfcguard.ui.puck.PuckLandscape
import com.andebugulin.nfcguard.ui.puck.PuckTitle

@Composable
internal fun WelcomeScreen(scroll: ScrollState, onTour: () -> Unit, onContinue: () -> Unit) {
    Box(
        Modifier.fillMaxSize().background(GrassPalette.Night).windowInsetsPadding(WindowInsets.systemBars),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxSize().padding(horizontal = 20.dp)) {
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    PuckTitle(stringResource(R.string.app_name), Modifier.weight(1f))
                    val compact = LocalConfiguration.current.screenWidthDp < 360 || LocalDensity.current.fontScale > 1.2f
                    val label = stringResource(R.string.tg_welcome_tour)
                    TextButton(onClick = onTour, modifier = Modifier.heightIn(min = 48.dp).testTag("tg_tour")) {
                        Icon(Icons.Default.PlayCircle, if (compact) label else null,
                            Modifier.size(20.dp), tint = GrassPalette.Lime)
                        if (!compact) {
                            Spacer(Modifier.width(6.dp))
                            Text(label, color = GrassPalette.Cream, fontSize = 14.sp)
                        }
                    }
                }
                Surface(shape = RoundedCornerShape(28.dp), color = GrassPalette.Panel) {
                    Column {
                        Column(Modifier.padding(start = 22.dp, top = 20.dp, end = 22.dp, bottom = 6.dp)) {
                            Text(stringResource(R.string.tg_welcome_title), color = GrassPalette.Cream,
                                fontWeight = FontWeight.Black, fontSize = 32.sp, lineHeight = 36.sp,
                                letterSpacing = (-.8).sp, modifier = Modifier.semantics { heading() })
                            Spacer(Modifier.height(8.dp))
                            Text(stringResource(R.string.tg_welcome_intro), color = GrassPalette.Fog,
                                fontSize = 16.sp, lineHeight = 22.sp)
                        }
                        PuckLandscape(daylight = true)
                    }
                }
                PermissionsPage(showProgress = true)
            }
            // The user can explore the app and return to permissions in Settings.
            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Lock, null, Modifier.size(15.dp), tint = GrassPalette.Fog)
                Spacer(Modifier.width(7.dp))
                Text(stringResource(R.string.tg_welcome_private), color = GrassPalette.Fog, fontSize = 13.sp,
                    lineHeight = 17.sp)
            }
            PuckButton(stringResource(R.string.onb_get_started), onContinue, Modifier.testTag("tg_get_started"))
            Spacer(Modifier.height(16.dp))
        }
    }
}
