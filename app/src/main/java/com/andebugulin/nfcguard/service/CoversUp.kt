package com.andebugulin.nfcguard.service

import android.view.View
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Our windows that can lie over another app, and so over a call or the emergency dialer. Only the main thread can take
 * one down. They also lie over the dialog in which Android offers to close an app that isn't responding.
 */
internal object CoversUp : View.OnAttachStateChangeListener {
    private val count = MutableStateFlow(0)

    override fun onViewAttachedToWindow(view: View) = count.update { it + 1 }

    /** Android calls this first and takes the window down after it, which can hang too. */
    override fun onViewDetachedFromWindow(view: View) =
        Dispatchers.Main.asExecutor().execute { count.update { it - 1 } }

    /** While one is up, calls [onStuck] if the main thread leaves two questions open: 5 to 8 seconds after it hangs. */
    suspend fun watch(onStuck: () -> Unit) = count.collectLatest { covers ->
        while (covers > 0) {
            delay(ASK_EVERY_MS)
            if (!mainAnswers() && !mainAnswers()) onStuck()
        }
    }

    /**
     * Every clock that runs while the main thread hangs also runs while Android has frozen our process. So this reads
     * none and counts short waits. However long the process was frozen, only the wait it was in is over afterwards.
     */
    private suspend fun mainAnswers(): Boolean {
        val answer = CompletableDeferred<Unit>()
        Dispatchers.Main.asExecutor().execute { answer.complete(Unit) }
        repeat(WAITS) { if (withTimeoutOrNull(WAIT_MS) { answer.await() } != null) return true }
        return false
    }

    private const val ASK_EVERY_MS = 2_500L
    private const val WAITS = 5
    private const val WAIT_MS = 500L
}
