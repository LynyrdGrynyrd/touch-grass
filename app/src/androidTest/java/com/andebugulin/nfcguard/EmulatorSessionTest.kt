package com.andebugulin.nfcguard

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import com.andebugulin.nfcguard.data.Permissions
import com.andebugulin.nfcguard.data.StatsRepository
import com.andebugulin.nfcguard.harness.GuardianHarness
import com.andebugulin.nfcguard.service.BlockerService
import com.andebugulin.nfcguard.ui.TestTags
import com.andebugulin.nfcguard.ui.puck.MeadowMilestone
import com.andebugulin.nfcguard.ui.puck.expectedRules
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Three invocations in separate app processes, after the ordinary upgrade and timing checks. */
class EmulatorSessionTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val original = byteArrayOf(4, 0xa1.toByte(), 0xb2.toByte(), 0xc3.toByte())
    private val replacement = byteArrayOf(4, 0x12, 0x34, 0x56)
    private val sticker = NfcTag("04123456", "Desk")

    @Test fun fiftiethSession() {
        val stage = InstrumentationRegistry.getArguments().getString("touchGrassStage")
        assumeTrue(stage in listOf("exchange", "finish", "persist"))
        assumeTrue(Build.VERSION.SDK_INT == 34 && Build.HARDWARE in setOf("ranchu", "goldfish"))
        val harness = GuardianHarness(compose)
        // MainActivity reconciles the active rules on resume, so require
        // the real grants before launch as well as before the next tap.
        if (stage != "persist") awaitPermissions(harness.context)
        val stats = StatsRepository.getInstance(harness.context)
        val prefs = harness.context.getSharedPreferences("guardian_stats", Context.MODE_PRIVATE)
        check(prefs.getInt("fixture_day", -1) in 1..7)
        val prior = harness.state
        try {
            when (stage) {
                "exchange" -> {
                    check(prior.activeModes.isEmpty() && prior.nfcTags.single() == NfcTag("04a1b2c3", "Desk"))
                    check(stats.log.value.completedPuckSessions == 3)
                    repeat(46) { stats.recordPuckCompletion() }
                    exchange(harness)
                    check(stats.log.value.completedPuckSessions == 49)
                    check(prefs.edit().putLong("fixture_start", harness.state.puckStartedAt.getValue("study")).commit())
                }
                "finish" -> {
                    check(prior.nfcTags.single() == sticker && prior.activeModes == setOf("study"))
                    check(prior.puckStartedAt.getValue("study") == prefs.getLong("fixture_start", -1L))
                    check(stats.log.value.completedPuckSessions == 49)
                    val activity = harness.launchWithTagReader()
                    waitForEnforcement(harness)
                    // End from the bottom of the real dashboard. The summary
                    // replaces the normal confirmation banner on this screen.
                    compose.onNodeWithTag("tap_check_link").performScrollTo().assertIsDisplayed()
                    // Both deliveries from the same contact must produce a single stop.
                    activity.onActivity { screen ->
                        val received = SystemClock.elapsedRealtime()
                        repeat(2) { screen.deliverTagId(replacement, received) }
                    }
                    compose.waitUntil(15_000) { stats.log.value.completedPuckSessions == 50 }
                    compose.waitUntil(10_000) { has("session:finish") }
                    val mode = prior.modes.single { it.id == "study" }
                    compose.onNodeWithText(harness.context.getString(R.string.tap_off, mode.name),
                        useUnmergedTree = true).assertIsDisplayed()
                    compose.onNodeWithText(harness.context.getString(R.string.meadow_found_fox),
                        useUnmergedTree = true).assertExists()
                    tap("session:done")
                    compose.onNodeWithTag("session:finish").assertDoesNotExist()
                    check(prefs.edit().commit())
                }
                "persist" -> {
                    harness.launchWithTagReader()
                    compose.onNodeWithTag("tg_controls").assertExists()
                    compose.onNodeWithTag("session:finish").assertDoesNotExist()
                }
            }
            if (stage != "exchange") {
                check(harness.state.nfcTags.single() == sticker)
                check(harness.state.modes.single { it.id == "study" }.effectiveNfcTagIds == listOf(sticker.id))
                check(harness.state.activeModes.isEmpty() && harness.state.puckStartedAt.isEmpty())
                val count = stats.log.value.completedPuckSessions
                check(count == 50 && MeadowMilestone.latest(count) == MeadowMilestone.FOX)
            }
            // Flush asynchronous app-state writes before the host restarts the app process.
            check(harness.context.getSharedPreferences("guardian_prefs", Context.MODE_PRIVATE).edit().commit())
        } finally {
            harness.close()
        }
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
            putString("tg_stage", stage)
            putString("tg_process", android.os.Process.myPid().toString())
            putString("tg_count", stats.log.value.completedPuckSessions.toString())
        })
    }

    private fun awaitPermissions(context: Context) {
        val deadline = SystemClock.elapsedRealtime() + 15_000L
        while (!Permissions.allEssentialGranted(context)) {
            if (SystemClock.elapsedRealtime() >= deadline) {
                val missing = buildList {
                    if (!Permissions.hasUsageStats(context)) add("tg_missing_usage")
                    if (!Permissions.hasOverlay(context)) add("tg_missing_overlay")
                    if (!Permissions.hasBatteryExemption(context)) add("tg_missing_battery")
                    if (Permissions.accessibilityIsRequired() && !Permissions.hasAccessibility(context)) {
                        add("tg_missing_accessibility")
                    }
                    if (Permissions.hasAutostart(context) == false) add("tg_missing_autostart")
                }
                error("Required test permissions unavailable ${missing.joinToString()}")
            }
            SystemClock.sleep(100)
        }
    }

    private fun waitForEnforcement(harness: GuardianHarness) {
        awaitPermissions(harness.context)
        compose.waitUntil(15_000) {
            harness.state.activeModes == setOf("study") && !BlockerService.idle.value &&
                BlockerService.enforcement.value == harness.state.expectedRules()
        }
    }

    private fun tap(tag: String) {
        compose.onNodeWithTag(tag).performScrollTo().performClick()
    }

    private fun has(tag: String) =
        compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun exchange(harness: GuardianHarness) {
        val activity = harness.launchWithTagReader()
        awaitPermissions(harness.context)
        activity.onActivity { it.deliverTagId(original) }
        waitForEnforcement(harness)
        val before = harness.state
        check(before.puckStartedAt.getValue("study") > 0)
        compose.waitUntil(10_000) { !has("tap_feedback") }
        tap("tg_controls")
        tap(TestTags.Home.NAV_NFC_TAGS)
        tap("replace:open")
        tap("replace:challenge")
        compose.onNodeWithTag(TestTags.Challenge.GIVE_UP).performClick()
        tap("replace:cancel")
        check(before == harness.state)

        tap("replace:open")
        tap("replace:challenge")
        compose.onNodeWithTag(TestTags.Challenge.GIVE_UP).assertExists()
        // Advance the Compose test clock only. Exercise the actual attention checks.
        var responses = 0
        val deadline = SystemClock.elapsedRealtime() + 160_000
        while (has(TestTags.Challenge.GIVE_UP)) {
            check(SystemClock.elapsedRealtime() < deadline && harness.state == before)
            compose.mainClock.advanceTimeBy(2_000)
            compose.onNodeWithTag(TestTags.Challenge.FAILED).assertDoesNotExist()
            if (has(TestTags.Challenge.PRESS)) {
                compose.onNodeWithTag(TestTags.Challenge.PRESS).assertIsDisplayed().performClick()
                responses++
            }
        }
        check(responses >= 6)
        compose.onNodeWithText(harness.context.getString(R.string.replace_first)).assertExists()
        activity.onActivity { it.deliverTagId(replacement) }
        compose.onNodeWithText(harness.context.getString(R.string.replace_second)).assertExists()
        SystemClock.sleep(1_100)
        activity.onActivity { it.deliverTagId(replacement) }
        compose.waitForIdle()
        check(before == harness.state)
        tap("replace:apply")
        val expected = before.copy(
            nfcTags = listOf(sticker),
            modes = before.modes.map { if (it.id == "study") it.copy(nfcTagIds = listOf(sticker.id)) else it }
        )
        compose.waitUntil(10_000) { harness.state == expected }
        tap("replace:test")
        compose.waitForIdle()
        SystemClock.sleep(1_100)
        activity.onActivity { it.deliverTagId(replacement) }
        compose.onNodeWithText(harness.context.getString(R.string.replace_test_passed, sticker.name)).assertExists()
        check(expected == harness.state)
        tap("replace:done")
        waitForEnforcement(harness)
        check(expected == harness.state)
    }
}
