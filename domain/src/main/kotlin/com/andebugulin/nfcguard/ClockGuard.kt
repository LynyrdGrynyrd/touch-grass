package com.andebugulin.nfcguard

import com.andebugulin.nfcguard.ScheduleClock.startMinuteOfDay
import java.util.TimeZone
import kotlin.math.abs
import kotlinx.serialization.Serializable

/**
 * The phone's clocks at one moment. A person can change [wall] and [zone].
 * [elapsed] counts real time since boot number [boot], and [network] is known
 * only once Android has fetched it after a boot.
 */
@Serializable
data class ClockReading(
    val boot: Int,
    val elapsed: Long,
    val wall: Long,
    val zone: String,
    val network: Long? = null
)

/** What [ClockGuard] remembers between readings. Stored beside [AppState], never in an export. */
@Serializable
data class ClockAnchor(
    val boot: Int,
    /** Wall time at which this boot began. Only a clock change moves it. */
    val bootedAt: Long,
    /** Wall time of the last save. */
    val seenAt: Long,
    val zone: String,
    /** Wall time minus network time. Carried through each change while network time is unknown. */
    val networkOffset: Long? = null,
    /** The time spent switched off has not been checked against network time yet. */
    val restarted: Boolean = false,
    /** How far local time is from home: the last local time that stood for a day. */
    val moved: Long = 0,
    /** Wall time at which it left home. */
    val leftAt: Long = 0
) {
    /** True when only time has passed, so there is nothing new to save. */
    fun isSameClock(other: ClockAnchor): Boolean =
        copy(seenAt = 0, networkOffset = null) == other.copy(seenAt = 0, networkOffset = null) &&
            (networkOffset == null) == (other.networkOffset == null)
}

/**
 * Keeps sessions on real time when the clock or time zone changes.
 *
 * Deadlines are stored as wall time. When the wall clock jumps, [follow] moves
 * every deadline by the same amount, so the real time left stays the same.
 * Schedules that have not started keep their local times.
 */
object ClockGuard {

    /** Two clocks cannot be read at the same instant. */
    private const val READING_ERROR = 500L
    /** Network time and the hardware clock can each be some seconds off across a restart. */
    private const val RESTART_ERROR = 10_000L
    /** Automatic corrections add up to minutes a year. They are not a move. */
    private const val DRIFT = 5 * 60_000L
    private const val DAY = 24 * 60 * 60_000L

    /** Bring [state] from the clock [anchor] knew to the clock of [now]. The first reading only sets the anchor. */
    fun follow(state: AppState, anchor: ClockAnchor?, now: ClockReading): Pair<AppState, ClockAnchor> {
        val bootedAt = now.wall - now.elapsed
        val offset = now.network?.let { now.wall - it }
        if (anchor == null) return state to ClockAnchor(now.boot, bootedAt, now.wall, now.zone, offset)

        // Elapsed time starts again with the phone. The boot count also goes up when
        // only Android restarts: elapsed time then carries on from before the last save.
        val sameBoot = now.elapsed >= anchor.seenAt - anchor.bootedAt - READING_ERROR &&
            (now.boot == anchor.boot || bootedAt <= anchor.seenAt - RESTART_ERROR)
        // How long the phone was off is unknown. Believe its clock, except that
        // this boot cannot have begun before the last save.
        val seen = if (sameBoot) (bootedAt - anchor.bootedAt).takeIf { abs(it) >= READING_ERROR } ?: 0
            else (bootedAt - anchor.seenAt).takeIf { it <= -RESTART_ERROR } ?: 0
        val restarted = anchor.restarted || !sameBoot
        val expected = anchor.networkOffset?.plus(seen)
        val unseen = if (offset == null || expected == null) 0
            else (offset - expected).takeIf { abs(it) >= RESTART_ERROR } ?: 0
        val jump = if (restarted) seen + unseen else seen

        val next = anchor.copy(
            boot = now.boot,
            bootedAt = if (sameBoot && seen == 0L) anchor.bootedAt else bootedAt,
            seenAt = now.wall,
            networkOffset = offset ?: expected,
            restarted = restarted && offset == null
        )
        if (jump == 0L && now.zone == anchor.zone) return state to next

        val from = TimeZone.getTimeZone(anchor.zone)
        val to = TimeZone.getTimeZone(now.zone)
        val before = now.wall - jump
        val moved = if (before - anchor.leftAt >= DAY) 0 else anchor.moved
        val atHome = abs(moved) <= DRIFT
        return onNewClock(state, jump, before, from, to) { atHome || it < anchor.leftAt } to next.copy(
            zone = now.zone,
            moved = moved + jump + to.getOffset(now.wall) - from.getOffset(now.wall),
            leftAt = if (atHome) now.wall else anchor.leftAt + jump
        )
    }

    private fun onNewClock(
        state: AppState, jump: Long, before: Long, from: TimeZone, to: TimeZone, startedAtHome: (Long) -> Boolean
    ): AppState {
        fun Map<String, Long>.moved() = mapValues { it.value + jump }
        val held = mutableMapOf<String, Long>()
        val skipped = state.skippedScheduleStarts.toMutableMap()
        for (schedule in state.schedules) {
            ScheduleTransitions.nextEnd(state, schedule, before, from)?.let { held[schedule.id] = it + jump }

            // A clock set back can bring round the start this session came from. It
            // already ran. A start that only ran because the clock was away does not
            // count: once the clock is back, that day still has to start.
            val started = state.scheduleLastStartedAt[schedule.id]?.takeIf(startedAtHome) ?: continue
            val ran = ScheduleTransitions.occurrenceAt(schedule, started, from) ?: continue
            val again = ScheduleClock.onDate(ran.date, ran.slot.startMinuteOfDay, to)
            if (again > started + jump && again < ran.endsAt + jump) {
                val day = ran.date.toEpochDay()
                skipped[schedule.id] = skipped[schedule.id].orEmpty().filter { it >= day - 7 }.toSet() + day
            }
        }
        return state.copy(
            timedModeDeactivations = state.timedModeDeactivations.moved(),
            timedModeReactivations = state.timedModeReactivations.moved(),
            scheduleLastStartedAt = state.scheduleLastStartedAt.moved(),
            puckStartedAt = state.puckStartedAt.moved(),
            skippedScheduleStarts = skipped,
            heldScheduleEnds = held
        )
    }
}
