package com.andebugulin.nfcguard.ui.puck

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.provider.Telephony
import android.telecom.TelecomManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.sync.AlarmDelivery
import com.andebugulin.nfcguard.ui.GrassPalette.Amber
import com.andebugulin.nfcguard.ui.GrassPalette.Cream
import com.andebugulin.nfcguard.ui.GrassPalette.Fog
import com.andebugulin.nfcguard.ui.GrassPalette.Lime
import com.andebugulin.nfcguard.ui.GrassPalette.Panel

/** Supplement the shared critical package list with user-selected defaults on this phone. */
internal fun trialExclusions(context: Context): Set<String> = buildSet {
    add(context.packageName)
    val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
    context.packageManager.queryIntentActivities(home, 0).mapNotNullTo(this) { it.activityInfo?.packageName }
    runCatching { context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage }.getOrNull()?.let { add(it) }
    runCatching { Telephony.Sms.getDefaultSmsPackage(context) }.getOrNull()?.let { add(it) }
    runCatching { Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD) }
        .getOrNull()?.substringBefore('/')?.let { add(it) }
}

internal fun timerAlarmReady(context: Context) =
    context.getSystemService(AlarmManager::class.java)?.let(AlarmDelivery::canDeliverExactly) == true

/** Recheck the selected app when the person confirms. Defaults can change during setup. */
internal fun canTryTimer(context: Context, app: String) = runCatching {
    val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(app)
    timerAlarmReady(context) && app !in trialExclusions(context) &&
        context.packageManager.queryIntentActivities(query, 0).any { it.activityInfo?.packageName == app }
}.getOrDefault(false)

@Composable
internal fun FirstTimerReview(
    appName: String?,
    permissions: Boolean,
    alarmReady: Boolean,
    saving: Boolean,
    failed: Boolean,
    challengeSeconds: Int,
    nfc: NfcAvailability,
    onPermissions: () -> Unit,
    onStart: () -> Unit
) {
    val context = LocalContext.current
    var alarmHelp by remember { mutableStateOf(false) }
    Text(stringResource(R.string.first_timer_title), color = Cream, fontSize = 29.sp,
        lineHeight = 34.sp, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
    if (appName == null) {
        Text(stringResource(R.string.first_timer_missing), color = Amber)
        return
    }
    Surface(color = Panel, shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Timer, null, tint = Lime, modifier = Modifier.size(22.dp))
                Text(stringResource(R.string.first_timer_name), color = Lime, fontWeight = FontWeight.SemiBold)
            }
            Text(stringResource(R.string.first_timer_app, appName), color = Cream,
                fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 28.sp)
            Text(stringResource(R.string.first_timer_how), color = Fog, lineHeight = 22.sp)
        }
    }
    if (nfc != NfcAvailability.UNAVAILABLE) {
        Text(stringResource(R.string.first_timer_nfc), color = Fog, fontSize = 15.sp, lineHeight = 21.sp)
    }
    Text(stringResource(R.string.first_timer_recovery, challengeSeconds), color = Fog,
        fontSize = 15.sp, lineHeight = 21.sp)
    when {
        !permissions -> PuckButton(stringResource(R.string.tg_permissions_hint), onPermissions)
        !alarmReady -> {
            Text(stringResource(if (alarmHelp) R.string.schedule_alarm_help else R.string.first_timer_alarm), color = Amber)
            PuckButton(stringResource(R.string.schedule_alarm_settings), {
                val action = if (Build.VERSION.SDK_INT >= 31) Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM
                    else Settings.ACTION_APPLICATION_DETAILS_SETTINGS
                alarmHelp = runCatching {
                    context.startActivity(Intent(action, Uri.fromParts("package", context.packageName, null)))
                }.isFailure
            })
        }
        else -> {
            if (failed) Text(stringResource(R.string.first_timer_error), color = Amber,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            PuckButton(stringResource(R.string.first_timer_start), onStart,
                Modifier.testTag("timer:start"), enabled = !saving)
        }
    }
}
