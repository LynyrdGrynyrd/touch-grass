package com.andebugulin.nfcguard.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import com.andebugulin.nfcguard.R

/**
 * UI copy for domain results that more than one screen has to report.
 *
 * `ActivationResult` lives in `:domain` and deliberately carries no strings —
 * it says what happened, not how to phrase it. Both the modes list and the
 * schedules list can hit the same conflict, and they had drifted into holding
 * their own copies of the sentence.
 */
@StringRes
val BLOCK_MODE_CONFLICT_MESSAGE = R.string.common_cant_mix_block_and_allow

/** Keep translated action labels intact. The original English resources are in capitals. */
@Composable
internal fun actionLabel(@StringRes id: Int): String {
    val label = stringResource(id)
    return if (LocalConfiguration.current.locales[0].language == "en") {
        label.lowercase().replaceFirstChar { it.titlecase() }
    } else label
}
