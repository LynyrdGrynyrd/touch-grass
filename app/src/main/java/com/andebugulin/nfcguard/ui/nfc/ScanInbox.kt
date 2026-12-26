package com.andebugulin.nfcguard.ui.nfc

import android.os.SystemClock
import kotlinx.coroutines.channels.Channel

/**
 * Main-thread input retained by the ViewModel through Activity recreation.
 * Identical reads are distinct events. Never save the queue or include IDs in diagnostics.
 */
internal class ScanInbox {
    private class Read(val id: String, val at: Long)
    private val pending = ArrayDeque<Read>()
    private val wake = Channel<Unit>(Channel.CONFLATED)

    fun deliver(id: String, receivedAt: Long = SystemClock.elapsedRealtime()) {
        if (pending.size == 8) pending.removeFirst()
        pending.addLast(Read(id, receivedAt))
        wake.trySend(Unit)
    }

    suspend fun collect(consume: (String, Long) -> Unit) {
        // Only the wakeup can be lost when Android cancels a collector mid-resume.
        // Drain on entry too, removing each ID synchronously with handling it.
        while (true) {
            while (pending.isNotEmpty()) {
                val read = pending.removeFirst()
                consume(read.id, read.at)
            }
            wake.receive()
        }
    }

    fun discard(): Long? = pending.lastOrNull()?.at.also { pending.clear() }
}
