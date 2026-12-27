package com.andebugulin.nfcguard.ui.nfc

import android.os.SystemClock
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.andebugulin.nfcguard.*
import com.andebugulin.nfcguard.ui.MinimalistTheme
import com.andebugulin.nfcguard.ui.puck.NfcAvailability
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w320dp-h480dp")
class ReplaceStickerScreenTest {
    @get:Rule val compose = createComposeRule()
    private val old = NfcTag("04aabbcc", "Quiet corner by the window")
    private val modes = listOf("Family", "Dinner", "Bedtime").mapIndexed { i, name ->
        Mode("m$i", name, listOf("social"), nfcTagIds = listOf(old.id), tagUnlockLimits = mapOf(old.id to 10L))
    }
    private val plan = StickerReplacement.review(AppState(modes = modes, nfcTags = listOf(old)), old.id)!!

    @Test fun cueNeedsAQuietSecondAndALiveReaderAndCannotConfirmASticker() {
        val swap = StickerSwap(plan)
        val reader = mutableStateOf(NfcAvailability.READY)
        // Mount in the lift step with the Compose clock paused (as after rotation).
        compose.mainClock.autoAdvance = false
        swap.read("04001122", SystemClock.elapsedRealtime())
        assertEquals(StickerSwap.Step.LIFT, swap.step)
        compose.setContent {
            MinimalistTheme {
                ReplaceStickerScreen(swap, reader.value, 90, {}, { error("Unexpected save") }, {})
            }
        }
        compose.mainClock.advanceTimeBy(200)
        compose.onNodeWithText("Lift the phone away", substring = true).assertExists()
        compose.onNodeWithText("Tap the new sticker now").assertDoesNotExist()
        compose.mainClock.advanceTimeBy(1100)
        compose.onNodeWithText("Tap the new sticker now").assertExists()
        compose.onNodeWithText("Lift the phone away", substring = true).assertExists()
        compose.mainClock.autoAdvance = true
        compose.runOnIdle {
            assertEquals(StickerSwap.Step.LIFT, swap.step)
            reader.value = NfcAvailability.OFF
        }
        compose.onNodeWithText("Tap the new sticker now").assertDoesNotExist()
        compose.onNodeWithTag("replace:apply").assertDoesNotExist()
    }

    @Test fun verifyRetryAndCancelStayReachableAtDoubleFontSizeWithoutDisclosingIds() {
        val swap = StickerSwap(plan)
        val next = "04001122"
        var saved = false
        var closed = false
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                MinimalistTheme {
                    ReplaceStickerScreen(swap, NfcAvailability.READY, 90, { closed = true }, { saved = true }, {})
                }
            }
        }
        compose.runOnIdle { swap.read(next, 0); swap.read(next, 1200) }
        compose.onNodeWithText("Bedtime", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(old.id, substring = true).assertDoesNotExist()
        compose.onNodeWithText(next, substring = true).assertDoesNotExist()
        for (name in listOf("apply", "retry", "cancel")) {
            val button = compose.onNodeWithTag("replace:$name").performScrollTo()
                .assertIsDisplayed().assertHasClickAction().assertHeightIsAtLeast(48.dp)
            if (name != "apply") button.performClick()
        }
        compose.runOnIdle {
            assertEquals(false, saved)
            assertEquals(true, closed)
            assertEquals(StickerSwap.Step.SCAN, swap.step)
        }
    }

    @Test
    @Config(qualifiers = "es-rES-w320dp-h480dp")
    fun spareStickerStaysInSpanishFromFirstTapToSavedSummary() {
        val state = AppState(nfcTags = listOf(old))
        val swap = StickerSwap(StickerReplacement.review(state, old.id)!!)
        compose.setContent {
            MinimalistTheme {
                ReplaceStickerScreen(swap, NfcAvailability.READY, 90, {}, {
                    check(it.startSaving() && it.update(state) != null)
                    it.finish(true)
                }, {})
            }
        }
        compose.onNodeWithText("Toca la nueva pegatina").assertExists()
        compose.runOnIdle { swap.read("04001122", 0) }
        compose.onNodeWithText("Un toque más").assertExists()
        compose.runOnIdle { swap.read("04001122", 1200) }
        compose.onNodeWithText("Ambos toques coinciden").assertExists()
        compose.onNodeWithText("Solo se transferirá", substring = true).assertExists()
        compose.onNodeWithText("Usar la nueva pegatina").performScrollTo().performClick()
        compose.onNodeWithText("Solo se transferirá", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Solo se ha transferido", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Probar mi nueva pegatina").assertExists()
    }

    @Test fun interruptedReviewCannotSaveAfterProcessRecreation() {
        compose.setContent {
            MinimalistTheme { ReplaceStickerScreen(null, NfcAvailability.READY, 90, {}, { error("stale") }, {}) }
        }
        compose.onNodeWithTag("replace:apply").assertDoesNotExist()
        compose.onNodeWithTag("replace:done").performScrollTo().assertIsDisplayed()
    }

    @Test fun savedStickerCanBeTestedAndDismissedAtDoubleFontSize() {
        val swap = StickerSwap(plan)
        val next = "04001122"
        swap.read(next, 0)
        swap.read(next, 1200)
        check(swap.startSaving() && swap.update(plan.reviewed) != null)
        swap.finish(true)
        var closed = false
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                MinimalistTheme {
                    ReplaceStickerScreen(swap, NfcAvailability.READY, 90, { closed = true }, { error("saved") }, {})
                }
            }
        }
        compose.onNodeWithTag("replace:test").performScrollTo().assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithTag("replace:apply").assertDoesNotExist()
        compose.onNodeWithTag("replace:done").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { swap.read(next, SystemClock.elapsedRealtime() + 5000) }
        compose.onNodeWithText("recognized", substring = true).assertExists()
        compose.onNodeWithText(next, substring = true).assertDoesNotExist()
        compose.onNodeWithTag("replace:done").performScrollTo().assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp).performClick()
        compose.runOnIdle { assertEquals(true, closed) }
    }
}
