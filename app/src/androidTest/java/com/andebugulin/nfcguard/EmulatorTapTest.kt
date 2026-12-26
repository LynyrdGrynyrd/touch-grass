package com.andebugulin.nfcguard

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import com.andebugulin.nfcguard.data.StatsRepository
import com.andebugulin.nfcguard.harness.GuardianHarness
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Run only after the candidate's upgrade check. No seed, reset, NFC radio or device grants. */
class EmulatorTapTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun practiceAfterUpdate() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("touchGrassStage") == "practice")
        assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val harness = GuardianHarness(compose)
        val context = harness.context
        val stats = StatsRepository.getInstance(context)
        val original = harness.state
        val progress = stats.log.value
        val desk = byteArrayOf(0x04, 0xa1.toByte(), 0xb2.toByte(), 0xc3.toByte())
        check(original.nfcTags.single() == NfcTag("04a1b2c3", "Desk"))
        check(original.activeModes.isEmpty() && progress.completedPuckSessions == 3)

        fun savedValues() = listOf(
            context.getSharedPreferences("guardian_prefs", Context.MODE_PRIVATE).getString("app_state", null),
            context.getSharedPreferences("guardian_stats", Context.MODE_PRIVATE).getString("stats_log", null)
        )
        val saved = savedValues()
        check(saved.all { it != null })
        fun unchanged() {
            check(harness.state == original && stats.log.value == progress)
            check(savedValues() == saved)
        }

        fun expect(headline: Int) {
            val message = context.getString(headline)
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(message)).fetchSemanticsNodes().isNotEmpty() }
            compose.waitForIdle()
            unchanged()
        }

        try {
            val activity = harness.launchWithTagReader()
            compose.onNodeWithTag("tap_check_link").performScrollTo().performClick()
            expect(R.string.practice_ready)

            // Start after Android has handed off an ID. Exercise formatting, routing and
            // actual Compose screens without fabricating a Tag or changing platform policy.
            activity.onActivity { it.deliverTagId(desk) }
            expect(R.string.practice_first)
            activity.onActivity { it.deliverTagId(byteArrayOf(0x04, 0x12, 0x34, 0x56)) }
            expect(R.string.practice_different)
            activity.onActivity { it.deliverTagId(null) }
            expect(R.string.tap_no_id)

            // A burst from one contact must leave the counter at one.
            SystemClock.sleep(1_100)
            activity.onActivity { screen -> repeat(3) { screen.deliverTagId(desk) } }
            expect(R.string.practice_first)
            activity.recreate()
            harness.useTestReader(activity)
            expect(R.string.practice_first)
            compose.onNodeWithText("Desk", substring = true).assertExists()

            // Only intentional reads need wall-clock separation. UI readiness is
            // checked independently before the next read, even on slow runners.
            for (headline in listOf(R.string.practice_second, R.string.practice_good)) {
                SystemClock.sleep(1_100)
                activity.onActivity { it.deliverTagId(desk) }
                expect(headline)
            }
            compose.onNodeWithText(context.getString(R.string.practice_count, 3), substring = true).assertExists()
            compose.onNodeWithText(context.getString(R.string.practice_done)).performScrollTo().performClick()
            compose.onNodeWithTag("tg_controls").assertExists()
        } finally {
            harness.close()
        }
        unchanged()
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
            putString("tg_stage", "practice")
            putString("tg_practice", "three_matches_recreated_unchanged")
        })
    }
}
