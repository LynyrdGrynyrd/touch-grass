package com.andebugulin.nfcguard.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.data.AppStateRepository
import com.andebugulin.nfcguard.data.StatsRepository
import com.andebugulin.nfcguard.ui.components.DialogKind
import com.andebugulin.nfcguard.ui.components.GuardianDialog
import com.andebugulin.nfcguard.ui.components.GuardianType
import kotlinx.coroutines.launch

/** Dismissal keeps both copies. A fresh launch offers the choice again. */
@Composable
internal fun StorageRecoveryPrompt(enabled: Boolean = true) {
    val context = LocalContext.current
    val config = AppStateRepository.getInstance(context)
    val stats = StatsRepository.getInstance(context)
    val configIssue by config.needsRecovery.collectAsStateWithLifecycle()
    val statsIssue by stats.needsRecovery.collectAsStateWithLifecycle()
    if (!configIssue && !statsIssue) return

    var deferredConfig by rememberSaveable { mutableStateOf(false) }
    var deferredStats by rememberSaveable { mutableStateOf(false) }
    if (!enabled) return
    val reviewingConfig = configIssue && !deferredConfig
    if (!reviewingConfig && (!statsIssue || deferredStats)) return

    // Never carry a destructive confirmation over to the other store.
    key(reviewingConfig) {
        var confirming by remember { mutableStateOf(false) }
        var saving by remember { mutableStateOf(false) }
        var failed by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()

        fun keepBoth() {
            if (reviewingConfig) deferredConfig = true else deferredStats = true
        }
        val title = when {
            confirming && reviewingConfig -> R.string.storage_replace_config_title
            confirming -> R.string.storage_replace_stats_title
            reviewingConfig -> R.string.storage_config_title
            else -> R.string.storage_stats_title
        }
        val message = when {
            failed -> R.string.storage_replace_failed
            confirming && reviewingConfig -> R.string.storage_replace_config_body
            confirming -> R.string.storage_replace_stats_body
            reviewingConfig -> R.string.storage_config_body
            else -> R.string.storage_stats_body
        }
        GuardianDialog(
            title = stringResource(title),
            kind = if (confirming) DialogKind.Delete else DialogKind.Warning,
            confirmLabel = stringResource(if (confirming) R.string.storage_replace else R.string.storage_keep),
            confirmColor = if (confirming) GuardianTheme.ErrorTextEmphasized else GuardianTheme.ButtonPrimary,
            confirmEnabled = !saving,
            confirmModifier = Modifier.testTag(if (confirming) "storage:replace" else "storage:keep"),
            onConfirm = {
                if (!confirming) keepBoth()
                else if (!saving) {
                    saving = true
                    scope.launch {
                        val replaced = if (reviewingConfig) config.replaceUnreadableOriginal()
                            else stats.replaceUnreadableOriginal()
                        if (!replaced) {
                            failed = true
                            confirming = false
                            saving = false
                        }
                    }
                }
            },
            dismissLabel = if (confirming) stringResource(R.string.home_cancel) else null,
            dismissModifier = Modifier.testTag("storage:cancel"),
            onDismiss = {
                if (!saving) {
                    if (confirming) confirming = false else keepBoth()
                }
            },
            dismissible = !saving
        ) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(message), style = GuardianType.Body, color = GuardianTheme.TextPrimary)
                if (!confirming) {
                    TextButton(modifier = Modifier.testTag("storage:review"), onClick = {
                        failed = false
                        confirming = true
                    }) {
                        Text(stringResource(R.string.storage_review), color = GuardianTheme.TextSecondary)
                    }
                }
            }
        }
    }
}
