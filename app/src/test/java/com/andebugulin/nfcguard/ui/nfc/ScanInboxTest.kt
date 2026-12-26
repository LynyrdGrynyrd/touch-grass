package com.andebugulin.nfcguard.ui.nfc

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ScanInboxTest {
    @Test fun discardsBothDispatchedAndBufferedReadsWhenLeavingPractice() = runTest {
        val inbox = ScanInbox()
        val delivered = mutableListOf<Pair<String, Long>>()
        backgroundScope.launch { inbox.collect { id, at -> delivered.add(id to at) } }
        runCurrent()
        inbox.deliver("old", 10)
        inbox.deliver("also old", 11)
        inbox.discard()
        inbox.deliver("new", 20)
        runCurrent()
        assertEquals(listOf("new" to 20L), delivered)
    }

    @Test fun recreatingAfterDispatchBeforeConsumptionDeliversExactlyOnce() = runTest {
        val inbox = ScanInbox()
        val delivered = mutableListOf<Pair<String, Long>>()
        val old = backgroundScope.launch { inbox.collect { id, at -> delivered.add(id to at) } }
        runCurrent()
        inbox.deliver("desk", 10)
        old.cancel()
        runCurrent()
        assertEquals(0, delivered.size)
        backgroundScope.launch { inbox.collect { id, at -> delivered.add(id to at) } }
        runCurrent()
        inbox.deliver("study", 20)
        runCurrent()
        assertEquals(listOf("desk" to 10L, "study" to 20L), delivered)
    }

    @Test fun retainsSeparateIdenticalReadsAndReceiptTimesBetweenCollectorsWithinABound() = runTest {
        val inbox = ScanInbox()
        repeat(12) { inbox.deliver("same", it.toLong()) }
        val delivered = mutableListOf<Pair<String, Long>>()
        backgroundScope.launch { inbox.collect { id, at -> delivered.add(id to at) } }
        runCurrent()
        assertEquals((4L..11L).map { "same" to it }, delivered)
    }
}
