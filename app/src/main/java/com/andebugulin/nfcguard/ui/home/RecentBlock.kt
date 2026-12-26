package com.andebugulin.nfcguard.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.andebugulin.nfcguard.service.GentlePauseView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.service.BlockReason
import com.andebugulin.nfcguard.service.BlockerService
import com.andebugulin.nfcguard.service.blockReason
import com.andebugulin.nfcguard.service.details
import com.andebugulin.nfcguard.service.hint
import com.andebugulin.nfcguard.service.title
import com.andebugulin.nfcguard.ui.GrassPalette.Cream
import com.andebugulin.nfcguard.ui.GrassPalette.Fog
import com.andebugulin.nfcguard.ui.GrassPalette.Lime
import com.andebugulin.nfcguard.ui.GrassPalette.Panel
import com.andebugulin.nfcguard.ui.visibleClock

/** The accessibility enforcer goes directly Home. Keep its explanation available on return. */
@Composable
internal fun RecentBlock(state: AppState) {
    val lastApp by BlockerService.recentBlock.collectAsStateWithLifecycle()
    val packageName = lastApp ?: return
    val active by BlockerService.enforcement.collectAsStateWithLifecycle()
    val enforcement = active ?: return
    val now by visibleClock(listOf(0L))
    val reason = remember(state, packageName, enforcement, now) {
        blockReason(state, packageName, now, enforcement)
    } ?: return
    BlockReasonCard(reason, now)
}

@Composable
internal fun BlockReasonCard(reason: BlockReason, now: Long) {
    val context = LocalContext.current
    val title = remember(context, reason.packageName) { reason.title(context) }
    Surface(color = Panel, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.block_why), color = Lime, fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
            Text(title, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = Cream, fontSize = 20.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold)
            Text(reason.details(context, now), color = Fog, fontSize = 15.sp, lineHeight = 21.sp)
            reason.intentions.forEach { note ->
                Text(stringResource(R.string.gentle_visit_reminder, note), color = Cream,
                    fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
            }
            if (reason.gentle) {
                AndroidView(
                    factory = { GentlePauseView(it, fromOverlay = false) },
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                    update = { it.bind(reason.packageName) }
                )
            } else if (reason.allowList || reason.causes.size > 1) {
                Text(stringResource(reason.hint()), color = Fog, fontSize = 15.sp, lineHeight = 21.sp)
            }
        }
    }
}
