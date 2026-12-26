package com.andebugulin.nfcguard

import java.time.DayOfWeek

/** A single observation about the displayed week. The log cannot tell us screen time or intent. */
sealed interface WeeklyReflection {
    data object NoAttempts : WeeklyReflection
    data class OneDay(val day: DayOfWeek, val count: Int) : WeeklyReflection
    data class Peak(val day: DayOfWeek, val count: Int, val total: Int) : WeeklyReflection
    data class PairOfDays(val first: DayOfWeek, val second: DayOfWeek, val each: Int) : WeeklyReflection
    data class Spread(val days: Int) : WeeklyReflection
}

/** Last week's tab shows all seven days. The current tab stops at today, including after a clock change. */
fun StatsSummary.reflection(previous: Boolean = false): WeeklyReflection? {
    val days = if (previous) lastWeek else thisWeek.take(todayIndex + 1)
    val counts = days.map { it.attemptCount }
    val activeDays = counts.count { it > 0 }
    if (activeDays == 0) {
        return if (days.any { it.nfcUnlocks > 0 || it.recoveries > 0 }) WeeklyReflection.NoAttempts else null
    }
    val peak = counts.max()
    val busiest = counts.indices.filter { counts[it] == peak }.map { DayOfWeek.of(it + 1) }
    return when {
        activeDays == 1 -> WeeklyReflection.OneDay(busiest.single(), peak)
        busiest.size == 1 -> WeeklyReflection.Peak(busiest.single(), peak, counts.sum())
        busiest.size == 2 -> WeeklyReflection.PairOfDays(busiest.first(), busiest.last(), peak)
        else -> WeeklyReflection.Spread(activeDays)
    }
}
