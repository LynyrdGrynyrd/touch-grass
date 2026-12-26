package com.andebugulin.nfcguard.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.flow.drop

/**
 * Recheck permissions after Android Settings, including split screen where both
 * activities can remain resumed. The caller can also signal a permission result.
 */
@Composable
internal fun rememberPermissionRefresh(): MutableIntState {
    val refresh = remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh.intValue++ }
    val window = LocalWindowInfo.current
    LaunchedEffect(window) {
        snapshotFlow { window.isWindowFocused }.drop(1).collect { focused ->
            if (focused) refresh.intValue++
        }
    }
    return refresh
}
