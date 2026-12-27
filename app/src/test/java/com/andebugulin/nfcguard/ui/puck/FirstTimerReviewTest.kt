package com.andebugulin.nfcguard.ui.puck

import android.app.AppOpsManager
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.os.PowerManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import com.andebugulin.nfcguard.testing.cancelViewModel
import com.andebugulin.nfcguard.testing.grantOverlayPermission
import com.andebugulin.nfcguard.testing.resetAppStateRepository
import com.andebugulin.nfcguard.ui.GuardianViewModel
import com.andebugulin.nfcguard.ui.MainNavigation
import com.andebugulin.nfcguard.ui.MinimalistTheme
import com.andebugulin.nfcguard.ui.onboarding.KEY_SEEN_ONBOARDING
import com.andebugulin.nfcguard.ui.onboarding.KEY_SETUP_COMPLETE
import com.andebugulin.nfcguard.ui.onboarding.PREFS_NAME
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlarmManager

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h640dp")
class FirstTimerReviewTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test @Config(qualifiers = "w320dp-h540dp")
    fun noNfcSetupPersistsOnlyAnExplicitlyReviewedTimerAtDoubleFontSize() =
        runFirstTimer(NfcAvailability.UNAVAILABLE)

    @Test fun readyReaderLetsPeopleChooseATimerInsteadOfPairing() =
        runFirstTimer(NfcAvailability.READY)

    @Test fun disabledReaderKeepsTimerChoiceWhenNfcTurnsOn() =
        runFirstTimer(NfcAvailability.OFF)

    private fun runFirstTimer(initial: NfcAvailability) {
        val reader = mutableStateOf(initial)
        val app = ApplicationProvider.getApplicationContext<Application>()
        app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_SEEN_ONBOARDING, true).putBoolean(KEY_SETUP_COMPLETE, true).commit()
        resetAppStateRepository()
        val pkg = "example.chatter"
        val info = ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                packageName = pkg
                name = "$pkg.MainActivity"
                applicationInfo = ApplicationInfo().apply { packageName = pkg; nonLocalizedLabel = "Chatter" }
            }
            nonLocalizedLabel = "Chatter"
        }
        for (target in listOf(null, pkg)) {
            @Suppress("DEPRECATION")
            shadowOf(app.packageManager).addResolveInfoForIntent(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(target), info)
        }
        shadowOf(app.getSystemService(AppOpsManager::class.java)).setMode(
            AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), app.packageName, AppOpsManager.MODE_ALLOWED)
        shadowOf(app.getSystemService(PowerManager::class.java)).setIgnoringBatteryOptimizations(app.packageName, true)
        grantOverlayPermission()
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val vm = GuardianViewModel(app)
        try {
            val registering = mutableStateOf(false)
            val restore = StateRestorationTester(compose)
            restore.setContent {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                    MinimalistTheme { MainNavigation(vm, registering, reader.value) }
                }
            }
            if (initial == NfcAvailability.UNAVAILABLE) {
                compose.onNodeWithText("Start with a timer").assertExists()
                compose.onNodeWithTag("tg_setup").assertDoesNotExist()
            } else {
                compose.onNodeWithTag("tg_setup").assertExists()
            }
            compose.onNodeWithTag("timer:open").performScrollTo().assertIsDisplayed().performClick()
            compose.waitUntil(5000) {
                compose.onAllNodes(hasTestTag("trial:picker")).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("trial:picker").performScrollToNode(hasTestTag("tg_app_$pkg"))
            compose.onNodeWithTag("tg_app_$pkg").assertIsDisplayed().performClick()
            compose.onNodeWithText("Review timer").assertIsDisplayed().performClick()
            compose.onNodeWithText("Pause Chatter for five minutes").assertExists()
            val nfcNote = compose.onNodeWithText("any sticker can open unlock options", substring = true)
            if (initial == NfcAvailability.UNAVAILABLE) nfcNote.assertDoesNotExist() else nfcNote.assertExists()
            compose.runOnIdle {
                assertEquals(false, registering.value)
                if (initial == NfcAvailability.OFF) reader.value = NfcAvailability.READY
            }
            restore.emulateSavedInstanceStateRestore()
            compose.waitUntil(5000) { compose.onAllNodes(hasTestTag("timer:start")).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Quick focus stays in Modes", substring = true).assertExists()
            compose.runOnIdle {
                assertTrue(vm.appState.value.modes.isEmpty())
                assertEquals(false, registering.value)
            }
            compose.onNodeWithTag("timer:start").performScrollTo().performClick()
            compose.onNodeWithTag("timer:open").assertDoesNotExist()
            compose.onNodeWithTag("tg_setup").assertDoesNotExist()
            if (initial == NfcAvailability.READY) {
                compose.runOnIdle { reader.value = NfcAvailability.OFF }
                compose.onNodeWithText("Open NFC settings").assertDoesNotExist()
            }
            compose.onNodeWithText("Recover access").performScrollTo().performClick()
            compose.runOnIdle {
                val state = vm.appState.value
                val mode = state.modes.single()
                assertEquals(listOf(pkg), mode.blockedApps)
                assertEquals(setOf(mode.id), state.activeModes)
                assertEquals(setOf(mode.id), state.timedModeDeactivations.keys)
                assertTrue(state.nfcTags.isEmpty())
                assertEquals(0, vm.statsLog.value.completedPuckSessions)
            }
        } finally { cancelViewModel(vm) }
    }

    @Test fun requiresPermissionsAndAlarmAccessBeforeShowingStartAtDoubleFontSize() {
        val permissions = mutableStateOf(false)
        val alarms = mutableStateOf(false)
        val actions = mutableListOf<String>()
        compose.setContent {
            MinimalistTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        FirstTimerReview("News", permissions.value, alarms.value, false, false, 180, NfcAvailability.UNAVAILABLE,
                            { actions.add("permissions") }, { actions.add("start") })
                    }
                }
            }
        }
        compose.onNodeWithTag("timer:start").assertDoesNotExist()
        compose.onNodeWithText("Review missing permissions").performScrollTo().performClick()
        compose.runOnIdle { permissions.value = true }
        compose.onNodeWithText("Open alarm settings").performScrollTo().assertExists()
        compose.onNodeWithTag("timer:start").assertDoesNotExist()
        compose.runOnIdle { alarms.value = true }
        compose.onNodeWithText("180-second challenge", substring = true).assertExists()
        compose.onNodeWithTag("timer:start").performScrollTo().performClick()
        assertEquals(listOf("permissions", "start"), actions)
    }

    @Test fun timedModesWithLinkedStickersKeepTheirNfcSettingsShortcut() {
        compose.setContent {
            MinimalistTheme {
                PuckStatus(null, false, NfcAvailability.OFF, enforcing = true,
                    timer = TimerSummary("Bedtime", 8, hasLinkedSticker = true))
            }
        }
        compose.onNodeWithText("Bedtime · 8 minutes left").assertExists()
        compose.onNodeWithText("Open NFC settings").assertExists()
    }

    @Test fun noCountdownOrSuccessUntilEnforcementMatches() {
        val confirmed = mutableStateOf(false)
        val minutes = mutableStateOf(1)
        val reader = mutableStateOf(NfcAvailability.READY)
        compose.setContent {
            MinimalistTheme {
                PuckStatus(null, false, reader.value, enforcing = confirmed.value,
                    timer = TimerSummary("Quick focus", minutes.value))
            }
        }
        compose.onNodeWithText("Focus requested").assertExists()
        compose.onNodeWithText("Quick focus · 1 minute left").assertDoesNotExist()
        compose.runOnIdle { confirmed.value = true }
        for (status in NfcAvailability.entries) {
            compose.runOnIdle { reader.value = status }
            compose.onNodeWithText("Focus is on").assertExists()
            compose.onNodeWithText("Quick focus · 1 minute left").assertExists()
            compose.onNodeWithText("Open NFC settings").assertDoesNotExist()
        }
        compose.runOnIdle { minutes.value = 0 }
        compose.onNodeWithText("The timer is up.", substring = true).assertExists()
    }
}
