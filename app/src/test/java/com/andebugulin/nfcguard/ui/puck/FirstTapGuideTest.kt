package com.andebugulin.nfcguard.ui.puck

import com.andebugulin.nfcguard.data.openSelectedApp
import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.Mode
import com.andebugulin.nfcguard.NfcTag
import com.andebugulin.nfcguard.service.blockReason
import com.andebugulin.nfcguard.ui.MinimalistTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h680dp")
class FirstTapGuideTest {
    @get:Rule val compose = createComposeRule()
    private val study = Mode("s", "Study", listOf("example.news"), tapToToggle = true)
    private val active = mutableStateOf(false)
    private val startedAt = mutableStateOf(1000L)
    private val confirmed = mutableStateOf(false)
    private val permissions = mutableStateOf(true)
    private val otherBlocks = mutableStateOf(false)
    private val nfc = mutableStateOf(NfcAvailability.READY)
    private val actions = mutableListOf<String>()

    private fun show(scale: Float = 1f, opens: Boolean = true, remaining: AppState? = null, flower: Boolean = false): StateRestorationTester {
        val tester = StateRestorationTester(compose)
        tester.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                MinimalistTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        FirstTapGuide(
                            mode = study, active = active.value,
                            startedAt = if (active.value) startedAt.value else null,
                            confirmed = confirmed.value, permissions = permissions.value, nfc = nfc.value,
                            completedSessions = 1, appName = "News", appBlocked = active.value || otherBlocks.value,
                            onOpenApp = { actions.add("open"); opens },
                            onReviewPermissions = { actions.add("permissions") },
                            onRecover = { actions.add("recover") },
                            remaining = remaining?.let { blockReason(it, "example.news") },
                            firstFlower = flower
                        )
                    }
                }
            }
        }
        return tester
    }

    @Test fun aTrialRequiresBothServiceTransitionsAndOnlyOpensAnAppOnRequest() {
        val restore = show()
        compose.onNodeWithText("Puck paired").assertIsDisplayed()
        compose.onNodeWithText("Lost your puck?", substring = true).performScrollTo().assertIsDisplayed()
        compose.runOnIdle { active.value = true }
        compose.onNodeWithText("Focus requested").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("tg_trial_open").assertDoesNotExist()
        compose.runOnIdle { confirmed.value = true }
        compose.onNodeWithText("Focus is on").assertIsDisplayed()
        compose.onNodeWithText("Try News").performScrollTo().performClick()
        restore.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Ready to finish?", substring = true).performScrollTo().assertIsDisplayed()
        assertEquals(listOf("open"), actions)

        compose.runOnIdle {
            active.value = false
            confirmed.value = false
        }
        compose.onNodeWithText("Puck mode ended").assertDoesNotExist()
        compose.onNodeWithTag("tg_trial_open").assertDoesNotExist()
        compose.runOnIdle { confirmed.value = true }
        compose.onNodeWithText("Puck mode ended").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Open News again").performScrollTo().performClick()
        assertEquals(listOf("open", "open"), actions)
    }

    @Test fun aLaterUnconfirmedSessionDoesNotInheritAPreviousSuccess() {
        active.value = true
        confirmed.value = true
        show()
        compose.onNodeWithText("Try News").performScrollTo().performClick()
        compose.runOnIdle {
            active.value = false
            otherBlocks.value = true
        }
        compose.onNodeWithText("Another mode still blocks News", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("tg_trial_open").assertDoesNotExist()
        compose.runOnIdle {
            startedAt.value += 10_000
            active.value = true
            confirmed.value = false
        }
        compose.onNodeWithText("Focus requested").assertExists()
        compose.runOnIdle {
            active.value = false
            confirmed.value = true
        }
        compose.onNodeWithText("Puck mode ended").assertDoesNotExist()
        compose.onNodeWithText("We couldn’t confirm", substring = true).assertExists()
    }

    @Test fun remainingTimerAndNamedStickerAreExplainedOnlyAfterNewRulesAreConfirmed() {
        val bedtime = Mode("bed", "Bedtime", listOf("example.news"))
        val work = Mode("desk", "Work", listOf("example.news"), nfcTagIds = listOf("07"), tapToToggle = true)
        val unrelated = Mode("other", "Games", listOf("example.game"))
        val overlap = AppState(modes = listOf(bedtime, work, unrelated),
            nfcTags = listOf(NfcTag("07", "Desk sticker")), activeModes = setOf("bed", "desk", "other"),
            timedModeDeactivations = mapOf("bed" to System.currentTimeMillis() + 900_000L))
        active.value = true
        confirmed.value = true
        val restore = show(scale = 2f, remaining = overlap, flower = true)
        compose.onNodeWithText("Try News").performScrollTo().performClick()
        compose.runOnIdle {
            otherBlocks.value = true
            active.value = false
            confirmed.value = false
        }
        compose.onNodeWithTag("trial:remaining").assertDoesNotExist()
        compose.runOnIdle { confirmed.value = true }
        restore.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Bedtime · Timer ends at", substring = true).assertExists()
        compose.onNodeWithText("Work · Tap Desk sticker to end", substring = true).assertExists()
        compose.onNodeWithText("Games", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Your first flower", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("tg_trial_open").assertDoesNotExist()
        compose.onNodeWithText("Recover access").performScrollTo().performClick()
        assertEquals(listOf("open", "recover"), actions)
        compose.runOnIdle { otherBlocks.value = false }
        compose.onNodeWithTag("trial:remaining").assertDoesNotExist()
        compose.onNodeWithText("Open News again").performScrollTo().assertIsDisplayed()
    }

    @Test fun theFirstFlowerOnlyAppearsAfterConfirmedCompletion() {
        active.value = true
        confirmed.value = true
        show(flower = true)
        compose.onNodeWithText("Your first flower", substring = true).assertDoesNotExist()
        compose.runOnIdle { active.value = false; confirmed.value = false }
        compose.onNodeWithText("Your first flower", substring = true).assertDoesNotExist()
        compose.runOnIdle { confirmed.value = true }
        compose.onNodeWithText("Your first flower", substring = true).performScrollTo().assertIsDisplayed()
    }

    @Test fun aTesterCanReviewSettingsAndRetryWithoutChangingFocus() {
        active.value = true
        confirmed.value = true
        show()
        compose.onNodeWithText("Try News").performScrollTo().performClick()
        compose.onNodeWithText("App still opened? Check settings").performScrollTo().performClick()
        compose.onNodeWithText("Try News").performScrollTo().assertIsDisplayed()
        assertEquals(listOf("open", "permissions"), actions)
    }

    @Test fun aSlowStartKeepsHelpAndRecoveryAvailableUntilConfirmed() {
        active.value = true
        val restore = show()
        compose.onNodeWithText("Check settings").assertDoesNotExist()
        compose.mainClock.advanceTimeBy(TAP_CONFIRMATION_TIMEOUT_MS + 100)
        compose.onNodeWithText("Focus status unclear").assertExists()
        restore.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Check settings").performScrollTo().performClick()
        compose.onNodeWithText("Recover access").performScrollTo().performClick()
        compose.onNodeWithTag("tg_trial_open").assertDoesNotExist()
        assertEquals(listOf("permissions", "recover"), actions)
        compose.runOnIdle { confirmed.value = true }
        compose.onNodeWithText("Check settings").assertDoesNotExist()
        compose.onNodeWithText("Try News").assertExists()
    }

    @Test fun aSlowStopOffersSettingsAndWaitsForTheServiceBeforeOfferingARecheck() {
        active.value = true
        confirmed.value = true
        show()
        compose.onNodeWithText("Try News").performScrollTo().performClick()
        compose.runOnIdle {
            active.value = false
            confirmed.value = false
        }
        compose.onNodeWithText("Checking your changes").assertExists()
        compose.mainClock.advanceTimeBy(TAP_CONFIRMATION_TIMEOUT_MS + 100)
        compose.onNodeWithText("Check settings").performScrollTo().performClick()
        assertEquals(listOf("open", "permissions"), actions)
        compose.onNodeWithText("Puck mode ended").assertDoesNotExist()
        compose.onNodeWithTag("tg_trial_open").assertDoesNotExist()
        compose.runOnIdle { confirmed.value = true }
        compose.onNodeWithText("Check settings").assertDoesNotExist()
        compose.onNodeWithText("Open News again").assertExists()
    }

    @Test fun aFailedLaunchKeepsTheCheckAvailable() {
        active.value = true
        confirmed.value = true
        show(opens = false)
        compose.onNodeWithText("Try News").performScrollTo().performClick()
        compose.onNodeWithText("Couldn’t open this app", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Try News").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Ready to finish?", substring = true).assertDoesNotExist()
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertFalse(app.openSelectedApp("com.example.not_installed"))
    }

    @Test @Config(qualifiers = "w320dp-h540dp")
    fun missingAccessAndANonfunctionalReaderOfferAWayOutWithLargeText() {
        permissions.value = false
        show(scale = 1.6f)
        compose.onNodeWithText("Review missing permissions").performScrollTo().performClick()
        compose.runOnIdle {
            active.value = true
            nfc.value = NfcAvailability.UNAVAILABLE
        }
        compose.onNodeWithText("Recover access").performScrollTo().performClick()
        assertEquals(listOf("permissions", "recover"), actions)
        compose.onNodeWithText("Focus is on").assertDoesNotExist()
        compose.onNodeWithTag("tg_trial_open").assertDoesNotExist()
    }
}
