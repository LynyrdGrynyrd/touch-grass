package com.andebugulin.nfcguard.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

class VisibleClockTest {
    @Test fun `countdowns round up until their deadline`() {
        assertEquals(2L, remainingMinutes(60_001, 0))
        assertEquals(1L, remainingMinutes(60_000, 0))
        assertEquals(1L, remainingMinutes(60_000, 59_999))
        assertEquals(0L, remainingMinutes(60_000, 60_000))
        assertEquals(0L, remainingMinutes(60_000, 60_001))
    }

    @Test fun `the next minute change can belong to the later timer`() {
        val timers = listOf(53_000L, 68_000L)
        assertEquals(8_000L, nextClockDelay(0, timers, ZoneOffset.UTC))
        assertEquals(45_000L, nextClockDelay(8_000, timers, ZoneOffset.UTC))
        assertEquals(60_000L, nextClockDelay(8_000, listOf(8_000L), ZoneOffset.UTC))
    }

    @Test fun `a short daylight saving day still ends at local midnight`() {
        val zone = ZoneId.of("America/New_York")
        val midnight = Instant.parse("2026-03-08T05:00:00Z").toEpochMilli()
        val end = midnight + 23 * 3_600_000L
        assertEquals(end - midnight, nextClockDelay(midnight, emptyList(), zone))
        assertEquals(500L, nextClockDelay(end - 500, listOf(end + 10_000), zone))
    }
}
