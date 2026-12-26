package com.andebugulin.nfcguard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.DayOfWeek.*
import java.time.LocalDate

class WeeklyReflectionTest {
    private val friday = LocalDate.of(2026, 1, 2)

    private fun summary(vararg records: Pair<String, DayStats>) =
        StatsLogic.summarize(StatsLog(records.toMap()), friday)

    private fun attempts(n: Int) = DayStats(mapOf("news" to n))

    @Test fun emptyWeeksHaveNoInsightEvenWithLifetimeProgress() {
        val data = StatsLogic.summarize(StatsLog(completedPuckSessions = 9), friday)
        assertNull(data.reflection())
        assertNull(data.reflection(previous = true))
    }

    @Test fun recoveryAndUnlockEventsDoNotBecomeBlockedAttempts() {
        val data = summary("2025-12-30" to DayStats(nfcUnlocks = 4, recoveries = 1))
        assertEquals(WeeklyReflection.NoAttempts, data.reflection())
    }

    @Test fun oneDayIsAnObservationAndNeverClaimsAWeeklyPeak() {
        val data = summary("2025-12-31" to attempts(1), "2026-01-01" to DayStats(nfcUnlocks = 2))
        assertEquals(WeeklyReflection.OneDay(WEDNESDAY, 1), data.reflection())
    }

    @Test fun busiestDayUsesAllAppsAndExcludesFutureRecordsAndOtherEvents() {
        val data = summary(
            "2025-12-29" to DayStats(mapOf("news" to 2, "mail" to 3)),
            "2026-01-01" to DayStats(mapOf("games" to 4), nfcUnlocks = 7),
            "2026-01-03" to attempts(20)
        )
        assertEquals(WeeklyReflection.Peak(MONDAY, 5, 9), data.reflection())
    }

    @Test fun twoPeaksAreReportedInCalendarOrder() {
        val data = summary("2026-01-02" to attempts(3), "2025-12-29" to attempts(3), "2025-12-31" to attempts(1))
        assertEquals(WeeklyReflection.PairOfDays(MONDAY, FRIDAY, 3), data.reflection())
    }

    @Test fun severalTiedDaysReportTheFullSpread() {
        val data = summary(
            "2025-12-29" to attempts(4), "2025-12-30" to attempts(4),
            "2025-12-31" to attempts(2), "2026-01-01" to attempts(4)
        )
        assertEquals(WeeklyReflection.Spread(4), data.reflection())
    }

    @Test fun selectingLastWeekIncludesItsWeekendEvenOnFriday() {
        val data = summary("2025-12-22" to attempts(3), "2025-12-28" to attempts(5))
        assertEquals(WeeklyReflection.Peak(SUNDAY, 5, 8), data.reflection(previous = true))
        assertNull(data.reflection())
    }
}
