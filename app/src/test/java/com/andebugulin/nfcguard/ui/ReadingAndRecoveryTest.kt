package com.andebugulin.nfcguard.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.andebugulin.nfcguard.ui.info.InfoScreen
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.ui.onboarding.PermissionsPage
import com.andebugulin.nfcguard.ui.onboarding.backgroundAdvice
import com.andebugulin.nfcguard.ui.onboarding.openBackgroundSettings
import com.andebugulin.nfcguard.ui.safety.SafeRegimeChallengeBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w320dp-h480dp")
class ReadingAndRecoveryTest {
    @get:Rule val compose = createComposeRule()

    private fun largeType(content: @Composable () -> Unit) = compose.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
            MinimalistTheme { content() }
        }
    }

    @Test fun reportLabelsWrapAndRetainFullSizeTargets() {
        largeType { InfoScreen(onBack = {}) }
        val issue = "Open blank GitHub issue"
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(issue))
        compose.onNodeWithText(issue).performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val layout = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(issue, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layout) }
        assertTrue(layout.single().lineCount > 1)
        assertFalse(layout.single().hasVisualOverflow)
        compose.onNodeWithText("Share summary").performScrollTo().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithContentDescription("VIEW EVENT LOG", substring = true)
            .performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
    }

    @Test fun blockingMethodRowsHaveIndependentNamesAndStates() {
        largeType { InfoScreen(onBack = {}) }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("OVERLAY MODE"))
        val overlay = compose.onNodeWithText("OVERLAY MODE")
        overlay.performScrollTo().assertHeightIsAtLeast(48.dp).assert(hasStateDescription("Details hidden"))
        overlay.performClick().assert(hasStateDescription("Details shown"))
        compose.onNodeWithText("A full-screen black panel", substring = true).assertExists()
        compose.onNodeWithText("FORCE-CLOSE MODE").assert(hasStateDescription("Details hidden"))
    }

    @Test fun permissionDetailsCanBeReadAndClosedIndependentlyOfGranting() {
        largeType { Column(Modifier.verticalScroll(rememberScrollState())) { PermissionsPage() } }
        val usage = compose.onNodeWithText("USAGE ACCESS")
        usage.assertHeightIsAtLeast(48.dp).assert(hasStateDescription("Details hidden"))
        usage.performClick().assert(hasStateDescription("Details shown"))
        usage.performClick().assert(hasStateDescription("Details hidden"))
    }

    @Test fun backgroundHelpIsOptionalAndReadableAtLargeType() {
        largeType { Column(Modifier.verticalScroll(rememberScrollState())) { PermissionsPage() } }
        val toggle = compose.onNodeWithText("Does blocking stop", substring = true)
        toggle.performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("Labels vary by phone", substring = true).performScrollTo().assertIsDisplayed()
        toggle.performScrollTo().performClick()
        compose.onNodeWithText("Labels vary by phone", substring = true).assertDoesNotExist()
    }

    @Test fun samsungSleepListFallsBackToAppInfoWithoutGuessingOnOtherPhones() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val requests = mutableListOf<android.content.Intent>()
        val device = object : android.content.ContextWrapper(app) {
            override fun startActivity(intent: android.content.Intent) {
                requests.add(intent)
                if (intent.`package` == "com.samsung.android.lool") throw SecurityException()
            }
        }
        device.openBackgroundSettings("SAMSUNG")
        assertEquals(2, requests.size)
        assertEquals("com.samsung.android.sm.ACTION_OPEN_CHECKABLE_LISTACTIVITY", requests.first().action)
        assertEquals(2, requests.first().getIntExtra("activity_type", -1))
        assertEquals(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, requests.last().action)
        assertEquals("package:${app.packageName}", requests.last().dataString)
        requests.clear()
        device.openBackgroundSettings("Other")
        assertEquals(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, requests.single().action)
        assertEquals(R.string.bg_help_xiaomi, backgroundAdvice("POCO"))
        assertEquals(R.string.bg_help_huawei, backgroundAdvice("HONOR"))
        assertEquals(R.string.bg_help_android, backgroundAdvice("Unknown"))
    }

    @Test fun expiredCheckShowsFailureAndCloseBeforeALongDescription() {
        var closed = false
        largeType {
            SafeRegimeChallengeBody(
                actionDescription = "Study and evening modes. ".repeat(18),
                totalSecondsLeft = 70, totalDurationSeconds = 90, cycleSecondsLeft = 0,
                inCheckPhase = true, failed = true, checksPassed = 0,
                onPress = {}, onFailedAction = { closed = true }, onCancel = {},
                modifier = Modifier.fillMaxWidth()
            )
        }
        compose.onNodeWithTag(TestTags.Challenge.PRESS).assertDoesNotExist()
        compose.onNodeWithTag(TestTags.Challenge.FAILED).assertIsDisplayed()
        compose.onNodeWithText("CLOSE").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(closed) }
    }

    @Test fun responseAndExitStayVisibleAndEnterRespondsExactlyOnce() {
        val checking = mutableStateOf(false)
        var answers = 0
        var cancellations = 0
        lateinit var input: InputModeManager
        largeType {
            input = LocalInputModeManager.current
            SafeRegimeChallengeBody(
                actionDescription = "Study and evening modes. ".repeat(18),
                totalSecondsLeft = 75, totalDurationSeconds = 90, cycleSecondsLeft = 5,
                inCheckPhase = checking.value, failed = false, checksPassed = 0,
                onPress = { answers++ }, onFailedAction = {}, onCancel = { cancellations++ },
                modifier = Modifier.fillMaxWidth()
            )
        }
        val exit = compose.onNodeWithTag(TestTags.Challenge.GIVE_UP)
        exit.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        compose.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
        exit.performSemanticsAction(SemanticsActions.RequestFocus)
        compose.runOnIdle { checking.value = true }
        val response = compose.onNodeWithTag(TestTags.Challenge.PRESS)
        response.assertIsDisplayed().assertHeightIsAtLeast(56.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
        exit.assertIsDisplayed()
        response.assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        compose.runOnIdle {
            assertEquals(1, answers)
            assertEquals(0, cancellations)
        }
        exit.performClick()
        compose.runOnIdle { assertEquals(1, cancellations) }
    }
}
