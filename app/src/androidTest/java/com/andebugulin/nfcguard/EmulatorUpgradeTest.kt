package com.andebugulin.nfcguard

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.andebugulin.nfcguard.data.AppStateRepository
import com.andebugulin.nfcguard.data.StatsRepository
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Only scripts/emulator_upgrade.py supplies the stage. Never reset state in setup or teardown. */
class EmulatorUpgradeTest {
    private val puck = NfcTag("04a1b2c3", "Desk")

    private fun fixture(day: Int) = AppState(
        modes = listOf(
            Mode(
                "study", "Study", listOf("example.offline.feed"),
                nfcTagIds = listOf(puck.id), tapToToggle = true,
                intention = "Read a chapter", gentle = true
            ),
            Mode("rest", "Rest", listOf("example.offline.video"))
        ),
        nfcTags = listOf(puck),
        schedules = listOf(
            Schedule(
                "night", "Evening", TimeSlot(listOf(DayTime(day, 22, 30, 7, 0))),
                listOf("rest"), hasEndTime = true
            )
        )
    )

    @Test fun rehearseUpdate() {
        val stage = InstrumentationRegistry.getArguments().getString("touchGrassStage")
        assumeTrue(stage == "seed" || stage == "verify")
        assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val prefs = context.getSharedPreferences("guardian_prefs", Context.MODE_PRIVATE)
        val statsPrefs = context.getSharedPreferences("guardian_stats", Context.MODE_PRIVATE)

        if (stage == "seed") {
            check(prefs.all.isEmpty() && statsPrefs.all.isEmpty()) { "Requires a fresh installation" }
            // Keep the overnight schedule outside the rehearsal window, even over midnight.
            val day = LocalDate.now().plusDays(2).dayOfWeek.value
            runBlocking { AppStateRepository.getInstance(context).update { fixture(day) } }
            val stats = StatsRepository.getInstance(context)
            repeat(3) { stats.recordPuckCompletion() }
            // Synchronous commits also flush pending apply() writes before Android kills this process.
            check(statsPrefs.edit().putInt("fixture_day", day).commit())
            check(prefs.edit()
                .putBoolean("has_seen_onboarding", true)
                .putBoolean("initial_permissions_granted", true)
                .putBoolean("safe_regime_enabled", true)
                .putInt("safe_regime_challenge_seconds", 120)
                .commit())
        }

        val day = statsPrefs.getInt("fixture_day", -1)
        assertTrue(day in 1..7)
        val state = AppStateRepository.getInstance(context).current
        assertEquals(fixture(day), state)
        assertEquals(3, StatsRepository.getInstance(context).log.value.completedPuckSessions)
        assertTrue(prefs.getBoolean("has_seen_onboarding", false))
        assertTrue(prefs.getBoolean("initial_permissions_granted", false))
        assertTrue(prefs.getBoolean("safe_regime_enabled", false))
        assertEquals(120, prefs.getInt("safe_regime_challenge_seconds", 0))

        val samples = measureToggleRules(state)
        instrumentation.sendStatus(0, Bundle().apply {
            putString("tg_stage", stage)
            putString("tg_rule_cycle_ns", samples.joinToString(","))
        })
    }

    // Pure rule evaluation on ART. No hardware, app state writes, enforcement or drawing in this loop.
    private fun measureToggleRules(state: AppState): List<Long> {
        fun cycle() {
            val start = NfcToggleLogic.apply(state, puck.id)
            check(start.outcome == NfcToggleLogic.Outcome.BLOCKED && "study" in start.state.activeModes)
            val stop = NfcToggleLogic.apply(start.state, puck.id)
            check(stop.outcome == NfcToggleLogic.Outcome.UNBLOCKED && stop.state.activeModes.isEmpty())
        }
        repeat(100) { cycle() }
        return List(9) {
            val start = SystemClock.elapsedRealtimeNanos()
            repeat(50) { cycle() }
            (SystemClock.elapsedRealtimeNanos() - start) / 50
        }
    }
}
