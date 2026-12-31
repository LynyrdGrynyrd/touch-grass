package com.andebugulin.nfcguard

import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone
import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A phone whose clock, time zone and power can change while real time passes.
 * [real] is the true time. Every test measures sessions against it.
 */
private class Phone(var state: AppState, start: Long, var zone: String = "UTC", var online: Boolean = false) {
    var real = start
    var offset = 0L
    var boot = 7
    var bootedAt = start - 40 * HOUR
    var anchor: ClockAnchor? = null

    val wall get() = real + offset
    private val timeZone get() = TimeZone.getTimeZone(zone)

    init { wake() }

    fun follow() {
        val reading = ClockReading(boot, real - bootedAt, wall, zone, real.takeIf { online })
        ClockGuard.follow(state, anchor, reading).let { (moved, next) -> state = moved; anchor = next }
    }

    /** What the app does at every alarm, clock change and start. */
    fun wake() {
        follow()
        val now = wall
        val at = ScheduleClock.momentOf(now, timeZone)
        for (id in ScheduleTransitions.missedScheduleEnds(state, at.day, at.minuteOfDay, now, timeZone))
            state = ScheduleTransitions.applyScheduleDeactivation(state, id).newState
        for (id in state.timedModeDeactivations.filterValues { it <= now }.keys)
            state = ScheduleTransitions.applyTimedModeDeactivation(state, id).newState
        for (id in ScheduleTransitions.missedScheduleStarts(state, at.day, at.minuteOfDay, now, timeZone))
            state = ScheduleTransitions.applyScheduleActivation(state, id, now, timeZone = timeZone).newState
        for (id in state.timedModeReactivations.filterValues { it <= now }.keys)
            state = NfcUnlockLogic.applyReactivation(state, id, now).newState
    }

    fun pass(millis: Long) { real += millis; wake() }
    fun moveClock(millis: Long) { offset += millis; wake() }
    fun travel(to: String) { zone = to; wake() }

    /** Off for [off], and back with the clock [moved] by anything that happened meanwhile. */
    fun restart(off: Long = MINUTE, moved: Long = 0, online: Boolean = false) {
        real += off
        offset += moved
        boot++
        bootedAt = real
        this.online = online
        real += 20_000
        wake()
    }

    fun on(mode: String = "m") = mode in state.activeModes

    /** Real time until [mode] turns [on], checked each minute. */
    fun minutesUntil(mode: String = "m", on: Boolean): Long {
        var minutes = 0L
        while (on(mode) != on) {
            check(minutes < 3 * 24 * 60) { "never changed" }
            pass(MINUTE)
            minutes++
        }
        return minutes
    }

    companion object {
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
        const val DAY = 24 * HOUR
    }
}

class ClockGuardTest {
    private val minute = Phone.MINUTE
    private val hour = Phone.HOUR
    private val day = Phone.DAY

    private fun at(time: String, zone: String = "UTC") =
        LocalDateTime.parse(time).atZone(ZoneId.of(zone)).toInstant().toEpochMilli()

    private fun assertNear(expected: Long, actual: Long, within: Long = 1) =
        assertTrue("$actual, expected $expected", abs(actual - expected) <= within)

    private val mode = Mode("m", "m", listOf("app.a"))
    private fun work(start: Int = 9, end: Int = 17, hasEnd: Boolean = true) = Schedule(
        "s", "s", TimeSlot((1..7).map { DayTime(it, start, 0, end, 0) }), listOf("m"), hasEnd
    )

    private fun timed(start: Long, length: Long, online: Boolean = false) = Phone(
        AppState(modes = listOf(mode), activeModes = setOf("m"), manuallyActivatedModes = setOf("m"),
            timedModeDeactivations = mapOf("m" to start + length)), start, online = online
    )

    /** Monday 12 October 2026, 10:00. The schedule started at nine. */
    private fun atWork(schedule: Schedule = work(), zone: String = "UTC", online: Boolean = false) =
        Phone(AppState(modes = listOf(mode), schedules = listOf(schedule)), at("2026-10-12T09:00", zone), zone, online)
            .apply { pass(hour) }

    // ─── Timers and breaks ─────────────────────────────────────────────────

    @Test fun a_timer_keeps_its_real_length_through_any_clock_change() {
        for (jump in listOf(2 * hour, -2 * hour, 3 * day, -400 * day, 61_000L, -5_000L)) {
            val phone = timed(at("2026-10-12T10:00"), hour)
            phone.pass(10 * minute)
            phone.moveClock(jump)
            assertTrue("$jump", phone.on())
            assertEquals("$jump", 50, phone.minutesUntil(on = false))
        }
    }

    @Test fun repeated_and_undone_changes_add_nothing() {
        val phone = timed(at("2026-10-12T10:00"), hour)
        repeat(30) {
            phone.moveClock(59_000)
            phone.pass(minute)
        }
        phone.moveClock(-30 * 59_000L)
        assertEquals(30, phone.minutesUntil(on = false))
    }

    @Test fun steps_too_small_to_see_still_add_up() {
        val phone = timed(at("2026-10-12T10:00"), hour)
        repeat(3000) {
            phone.offset += 400
            phone.follow()
        }
        assertNear(phone.wall + hour, phone.state.timedModeDeactivations.getValue("m"), within = 500)
    }

    @Test fun a_break_ends_after_its_real_length_and_the_timer_resumes() {
        for (jump in listOf(-3 * hour, 3 * hour)) {
            val phone = timed(at("2026-10-12T10:00"), hour)
            phone.state = phone.state.copy(activeModes = emptySet(), timedModeDeactivations = emptyMap(),
                timedModeReactivations = mapOf("m" to phone.wall + 5 * minute),
                pausedModeRemainingMs = mapOf("m" to hour))
            phone.pass(minute)
            phone.moveClock(jump)
            assertFalse(phone.on())
            assertEquals("$jump", 4, phone.minutesUntil(on = true))
            phone.moveClock(jump)
            assertEquals("$jump", 60, phone.minutesUntil(on = false))
        }
    }

    @Test fun start_times_move_too() {
        val phone = timed(at("2026-10-12T10:00"), hour)
        phone.state = phone.state.copy(puckStartedAt = mapOf("m" to phone.wall))
        phone.pass(10 * minute)
        phone.moveClock(-5 * hour)
        assertEquals(10 * minute, phone.wall - phone.state.puckStartedAt.getValue("m"))
    }

    // ─── A running schedule ────────────────────────────────────────────────

    @Test fun a_running_schedule_ends_after_the_real_time_that_was_left() {
        for (jump in listOf(8 * hour, 30 * minute, -30 * minute, -2 * hour, 12 * hour, 50 * hour, -48 * hour)) {
            val phone = atWork()
            phone.moveClock(jump)
            assertTrue("$jump", phone.on())
            assertEquals("$jump", 7 * 60, phone.minutesUntil(on = false))
        }
    }

    /** Another date's start falls due on the new clock before the held session is over. */
    @Test fun a_new_start_can_carry_a_held_session_on_but_never_shorten_it() {
        for ((jump, hours) in listOf(16 * hour to 15, -50 * hour to 9)) {
            val phone = atWork()
            phone.moveClock(jump)
            assertEquals("$jump", hours * 60L, phone.minutesUntil(on = false))
        }
    }

    @Test fun a_schedule_does_not_come_round_twice() {
        val phone = atWork()
        phone.moveClock(-2 * hour)
        phone.minutesUntil(on = false)
        // 15:00 on the phone, inside its hours, and it already ran.
        assertFalse(phone.on())
        assertEquals(18 * 60, phone.minutesUntil(on = true))
    }

    @Test fun unlocking_then_setting_the_clock_back_does_not_start_it_again() {
        val phone = atWork()
        phone.state = phone.state.copy(activeModes = emptySet(), activeSchedules = emptySet(),
            deactivatedSchedules = setOf("s"))
        phone.moveClock(-2 * hour)
        assertEquals(25 * 60, phone.minutesUntil(on = true))
    }

    @Test fun a_start_brought_on_by_a_wrong_clock_does_not_use_up_the_day() {
        val phone = Phone(AppState(modes = listOf(mode), schedules = listOf(work())), at("2026-10-12T06:00"))
        phone.moveClock(3 * hour)
        assertTrue(phone.on())
        phone.state = phone.state.copy(activeModes = emptySet(), activeSchedules = emptySet(),
            deactivatedSchedules = setOf("s"))
        phone.moveClock(-3 * hour)
        assertFalse(phone.on())
        assertEquals(3 * 60, phone.minutesUntil(on = true))
        assertEquals(8 * 60, phone.minutesUntil(on = false))
    }

    @Test fun a_clock_put_right_leaves_every_later_day_alone() {
        for (jump in listOf(5 * hour, -5 * hour, 26 * hour, -26 * hour)) {
            val phone = atWork()
            phone.moveClock(jump)
            phone.pass(10 * minute)
            phone.moveClock(-jump)
            assertEquals("$jump", 6 * 60 + 50, phone.minutesUntil(on = false))
            assertEquals("$jump", 16 * 60, phone.minutesUntil(on = true))
            assertEquals("$jump", 8 * 60, phone.minutesUntil(on = false))
        }
    }

    @Test fun a_schedule_that_has_not_started_follows_the_new_clock() {
        val phone = Phone(AppState(modes = listOf(mode), schedules = listOf(work())), at("2026-10-12T06:00"))
        phone.moveClock(hour)
        assertEquals(2 * 60, phone.minutesUntil(on = true))
        assertEquals(8 * 60, phone.minutesUntil(on = false))
    }

    @Test fun an_overnight_schedule_survives_a_jump_past_its_end() {
        val phone = Phone(AppState(modes = listOf(mode), schedules = listOf(work(22, 7))), at("2026-10-12T22:00"))
        phone.pass(hour)
        phone.moveClock(9 * hour)
        assertEquals(8 * 60, phone.minutesUntil(on = false))
    }

    @Test fun a_break_from_a_schedule_and_the_schedule_both_keep_real_time() {
        val phone = atWork()
        phone.state = phone.state.copy(activeModes = emptySet(), activeSchedules = emptySet(),
            deactivatedSchedules = setOf("s"), timedModeReactivations = mapOf("m" to phone.wall + 10 * minute))
        phone.moveClock(9 * hour)
        assertEquals(10, phone.minutesUntil(on = true))
        assertEquals(6 * 60 + 50, phone.minutesUntil(on = false))
    }

    @Test fun a_tag_still_pauses_a_schedule_that_the_clock_moved_outside_its_hours() {
        val phone = atWork()
        phone.moveClock(9 * hour)
        val pending = NfcUnlockLogic.computePendingUnlock(phone.state, "tag", 1, 19 * 60)!!
        assertEquals(setOf("s"), pending.schedulesToDeactivate)
        phone.state = NfcUnlockLogic.applyUnlock(
            phone.state, pending, null, phone.wall + 10 * minute, phone.wall, 1, 19 * 60
        ).newState
        assertEquals(setOf("s"), phone.state.deactivatedSchedules)
        assertEquals(10, phone.minutesUntil(on = true))
        assertEquals(setOf("s"), phone.state.activeSchedules)
        assertEquals(6 * 60 + 50, phone.minutesUntil(on = false))
    }

    @Test fun a_mode_started_by_hand_still_ends_with_its_schedule_in_real_time() {
        val phone = Phone(AppState(modes = listOf(mode), schedules = listOf(work()), activeModes = setOf("m"),
            manuallyActivatedModes = setOf("m")), at("2026-10-12T08:00"))
        phone.moveClock(8 * hour + 30 * minute)
        assertEquals(9 * 60, phone.minutesUntil(on = false))
    }

    @Test fun a_schedule_without_an_end_stays_on() {
        val phone = atWork(work(hasEnd = false))
        phone.moveClock(30 * hour)
        phone.pass(20 * hour)
        assertTrue(phone.on())
        assertTrue(phone.state.heldScheduleEnds.isEmpty())
    }

    @Test fun the_end_on_screen_follows_the_held_end() {
        val phone = atWork()
        phone.moveClock(8 * hour)
        val now = ScheduleClock.momentOf(phone.wall, TimeZone.getTimeZone("UTC"))
        assertEquals(1 * 60, ScheduleClock.modeHeldUntil(phone.state, "m", now, TimeZone.getTimeZone("UTC")))
        val window = SchedulePlan.week(phone.state, phone.wall, TimeZone.getTimeZone("UTC")).first()
        assertEquals(phone.real + 7 * hour + phone.offset, window.end)
    }

    // ─── Travel, daylight saving and small corrections ─────────────────────

    @Test fun travel_keeps_the_running_session_and_moves_the_next_one_to_local_time() {
        for ((to, next) in listOf("America/New_York" to 20, "Asia/Tokyo" to 7)) {
            val phone = atWork()
            phone.travel(to)
            assertEquals(to, 7 * 60, phone.minutesUntil(on = false))
            assertEquals(to, next * 60L, phone.minutesUntil(on = true))
            assertEquals(to, 8 * 60, phone.minutesUntil(on = false))
        }
    }

    @Test fun daylight_saving_needs_no_correction() {
        // Berlin goes from 03:00 back to 02:00 on 25 October 2026.
        val phone = Phone(AppState(modes = listOf(mode), schedules = listOf(work(22, 7))),
            at("2026-10-24T22:00", "Europe/Berlin"), "Europe/Berlin")
        assertEquals(10 * 60, phone.minutesUntil(on = false))
        assertTrue(phone.state.heldScheduleEnds.isEmpty())
        assertEquals(15 * 60, phone.minutesUntil(on = true))
    }

    @Test fun network_corrections_change_nothing_a_person_would_notice() {
        val phone = atWork()
        repeat(20) {
            phone.moveClock(if (it % 2 == 0) 1_500 else -900)
            phone.pass(5 * minute)
        }
        assertNear(7 * 60 - 100L, phone.minutesUntil(on = false))
        assertNear(16 * 60L, phone.minutesUntil(on = true))
    }

    // ─── Restarts ──────────────────────────────────────────────────────────

    @Test fun an_ordinary_restart_counts_the_time_spent_off() {
        for (online in listOf(true, false)) {
            val phone = timed(at("2026-10-12T10:00"), hour, online)
            phone.restart(off = 10 * minute, online = online)
            assertEquals(phone.real - 20_000 + 50 * minute, phone.state.timedModeDeactivations["m"])
        }
    }

    @Test fun a_change_then_a_restart_is_still_one_change() {
        val phone = timed(at("2026-10-12T10:00"), hour)
        phone.moveClock(5 * hour)
        phone.restart()
        assertTrue(phone.on())
        phone.moveClock(-5 * hour)
        assertNear(58, phone.minutesUntil(on = false))
    }

    @Test fun a_clock_that_moved_while_off_is_caught_by_network_time() {
        for (jump in listOf(5 * hour, -5 * hour)) {
            val phone = timed(at("2026-10-12T10:00"), hour, online = true)
            phone.restart(off = 5 * minute, moved = jump, online = true)
            assertNear(54, phone.minutesUntil(on = false))
        }
    }

    @Test fun network_time_arriving_later_still_corrects_the_restart() {
        val phone = timed(at("2026-10-12T10:00"), 3 * hour, online = true)
        phone.restart(off = 5 * minute, moved = hour)
        phone.pass(10 * minute)
        phone.online = true
        assertNear(2 * 60 + 45L, phone.minutesUntil(on = false))
    }

    @Test fun a_clock_that_lost_its_time_while_off_does_not_stretch_a_session() {
        val phone = timed(at("2026-10-12T10:00"), hour)
        phone.restart(off = 10 * minute, moved = -20_000 * day)
        // The time off is unknown without network time. It never counts as more than it was.
        val left = phone.state.timedModeDeactivations.getValue("m") - phone.wall
        assertTrue("$left", left in 49 * minute..hour)
        phone.moveClock(20_000 * day)
        assertEquals(left - minute, phone.state.timedModeDeactivations.getValue("m") - phone.apply { pass(minute) }.wall)
    }

    /** The limit of this design. A clock changed before the first reading of a boot, offline, is believed. */
    @Test fun a_forward_change_while_off_and_offline_is_believed() {
        val phone = timed(at("2026-10-12T10:00"), hour)
        phone.restart(moved = 5 * hour)
        assertFalse(phone.on())
    }

    /** Android counts this as a boot. The kernel, and so elapsed time, carries on. */
    @Test fun a_crash_of_android_itself_is_not_a_clock_change() {
        for (jump in listOf(0L, -2 * hour)) {
            val phone = timed(at("2026-10-12T10:00"), hour)
            phone.boot++
            phone.pass(minute)
            phone.boot++
            phone.moveClock(jump)
            assertEquals("$jump", 59, phone.minutesUntil(on = false))
        }
    }

    @Test fun a_phone_that_does_not_count_boots_still_notices_a_restart() {
        val phone = timed(at("2026-10-12T10:00"), hour, online = true)
        phone.boot--
        phone.follow()
        val same = phone.boot
        phone.restart(off = 5 * minute, online = true)
        phone.boot = same
        assertNear(54, phone.minutesUntil(on = false))
    }

    // ─── What is stored ────────────────────────────────────────────────────

    @Test fun a_session_saved_before_this_existed_carries_on() {
        val start = at("2026-10-12T10:00")
        val saved = AppState(modes = listOf(mode), activeModes = setOf("m"),
            timedModeDeactivations = mapOf("m" to start + hour))
        val (state, anchor) = ClockGuard.follow(saved, null, ClockReading(3, 9 * hour, start, "UTC"))
        assertEquals(saved, state)
        assertEquals(start - 9 * hour, anchor.bootedAt)
        assertNull(anchor.networkOffset)
    }

    @Test fun new_hours_replace_a_held_end() {
        val phone = atWork()
        phone.moveClock(2 * hour)
        assertEquals(setOf("s"), phone.state.heldScheduleEnds.keys)
        val renamed = SchedulePlan.withSchedules(phone.state, listOf(work().copy(name = "x")), phone.wall)
        assertEquals(phone.state.heldScheduleEnds, renamed.heldScheduleEnds)
        val edited = SchedulePlan.withSchedules(phone.state, listOf(work(9, 20)), phone.wall)
        assertTrue(edited.heldScheduleEnds.isEmpty())
    }

    // ─── Any mix of changes ────────────────────────────────────────────────

    @Test fun no_mix_of_changes_ends_a_session_early_or_late() {
        val zones = listOf("UTC", "Asia/Tokyo", "America/New_York", "Pacific/Kiritimati", "Asia/Kathmandu")
        for (seed in 0 until 400) {
            val random = Random(seed)
            val timer = random.nextBoolean()
            val phone = if (timer) timed(at("2026-10-12T10:00"), 7 * hour, online = true) else atWork(online = true)
            val end = at("2026-10-12T17:00")
            while (phone.real < end + hour) {
                when (random.nextInt(6)) {
                    0 -> phone.moveClock(random.nextLong(-3 * hour, 3 * hour))
                    1 -> phone.moveClock(random.nextLong(-40 * day, 40 * day))
                    2 -> phone.travel(zones.random(random))
                    3 -> phone.restart(random.nextLong(5 * minute), random.nextLong(-3 * hour, 3 * hour), online = true)
                    4 -> phone.moveClock(-phone.offset)
                    else -> Unit
                }
                phone.pass(random.nextLong(20 * minute))
                // A new start on the new clock may carry on past the real end. Nothing may stop early.
                val left = end - phone.real
                if (left > minute) assertTrue("seed $seed, $left ms left", phone.on())
                else if (timer && left < -minute) assertFalse("seed $seed, $left ms left", phone.on())
            }
        }
    }
}
