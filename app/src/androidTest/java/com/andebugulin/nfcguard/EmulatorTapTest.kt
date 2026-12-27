package com.andebugulin.nfcguard

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.andebugulin.nfcguard.ui.TestTags
import com.andebugulin.nfcguard.ui.nfc.TapPractice
import com.andebugulin.nfcguard.ui.puck.MeadowSeason
import com.andebugulin.nfcguard.ui.puck.drawMeadowFrame
import kotlinx.serialization.json.Json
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

            fun tap(tag: String) {
                compose.onNodeWithTag(tag).performScrollTo().assertHasClickAction()
                    .assertHeightIsAtLeast(48.dp).performClick()
            }
            unchanged()
            compose.onNodeWithTag("tg_controls").performClick()
            tap(TestTags.Home.NAV_NFC_TAGS)
            val replacement = byteArrayOf(0x04, 0x12, 0x34, 0x56)
            fun changeSticker(bytes: ByteArray, id: String, recreate: Boolean) {
                val before = harness.state
                tap("replace:open")
                activity.onActivity { screen -> repeat(2) { screen.deliverTagId(bytes) } }
                compose.waitForIdle()
                compose.onNodeWithText(context.getString(R.string.replace_second)).assertExists()
                compose.onNodeWithTag("replace:apply").assertDoesNotExist()
                if (recreate) {
                    activity.recreate()
                    harness.useTestReader(activity)
                }
                // Wait for both the real reader interval and its visible cue after recreation.
                val start = SystemClock.elapsedRealtime()
                val ready = context.getString(R.string.sticker_tap_now)
                compose.waitUntil(10_000) {
                    SystemClock.elapsedRealtime() - start >= TapPractice.LIFT_MS &&
                        compose.onAllNodes(hasText(ready)).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("replace:apply").assertDoesNotExist()
                activity.onActivity { it.deliverTagId(bytes) }
                compose.waitForIdle()
                check(harness.state == before)
                tap("replace:apply")
                val expected = original.copy(
                    nfcTags = listOf(NfcTag(id, "Desk")),
                    modes = original.modes.map { if (it.id == "study") it.copy(nfcTagIds = listOf(id)) else it }
                )
                compose.waitUntil(10_000) { harness.state == expected }
                compose.waitForIdle()
                check(Json.decodeFromString<AppState>(checkNotNull(savedValues().first())) == expected)
                val echoAt = SystemClock.elapsedRealtime()
                tap("replace:done")
                activity.onActivity { it.deliverTagId(bytes, echoAt) }
                compose.waitForIdle()
                check(harness.state == expected && progress == stats.log.value)
            }
            changeSticker(replacement, "04123456", true)
            changeSticker(desk, "04a1b2c3", false)
        } finally {
            harness.close()
        }
        // A write may serialize new default fields. Check decoded state after the round trip.
        check(harness.state == original && progress == stats.log.value && savedValues().last() == saved.last())
        val samples = meadowDrawTimes()
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
            putString("tg_stage", "practice")
            putString("tg_practice", "three_matches_recreated_unchanged")
            putString("tg_swap", "round_trip_saved")
            putString("tg_meadow_ns", samples.joinToString(","))
        })
    }

    /** Software rasterization only. Neither GPU presentation nor display frame rate. */
    private fun meadowDrawTimes(): List<Long> {
        val bitmap = Bitmap.createBitmap(720, 328, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(android.graphics.Canvas(bitmap))
        val scope = CanvasDrawScope()
        val size = Size(720f, 328f)
        val density = Density(1f)
        fun draw(frame: Int) = scope.draw(density, LayoutDirection.Ltr, canvas, size) {
            drawMeadowFrame(MeadowSeason.WINTER, 0f, 365f, frame / 24f)
        }
        return try {
            repeat(12, ::draw)
            List(9) { frame ->
                val start = SystemClock.elapsedRealtimeNanos()
                draw(frame + 12)
                SystemClock.elapsedRealtimeNanos() - start
            }
        } finally {
            bitmap.recycle()
        }
    }
}
