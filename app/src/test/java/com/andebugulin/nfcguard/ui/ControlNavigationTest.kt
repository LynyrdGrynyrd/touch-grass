package com.andebugulin.nfcguard.ui

import android.app.Application
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.andebugulin.nfcguard.testing.cancelViewModel
import com.andebugulin.nfcguard.testing.resetAppStateRepository
import com.andebugulin.nfcguard.ui.onboarding.KEY_SEEN_ONBOARDING
import com.andebugulin.nfcguard.ui.onboarding.KEY_SETUP_COMPLETE
import com.andebugulin.nfcguard.ui.onboarding.PREFS_NAME
import com.andebugulin.nfcguard.ui.puck.NfcAvailability
import com.andebugulin.nfcguard.data.ConfigManager
import com.andebugulin.nfcguard.testing.mode
import com.andebugulin.nfcguard.testing.tag
import org.junit.Assert.assertEquals
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Compose the actual routes and exercise both the screen arrow and Android Back. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h640dp")
class ControlNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var vm: GuardianViewModel
    private fun scan(id: String) {
        vm.scans.deliver(id)
    }
    private val registering = mutableStateOf(false)
    private lateinit var restoration: StateRestorationTester

    @Before fun launch() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_SEEN_ONBOARDING, true).putBoolean(KEY_SETUP_COMPLETE, true).commit()
        resetAppStateRepository()
        vm = GuardianViewModel(app)
        restoration = StateRestorationTester(compose)
        restoration.setContent {
            MinimalistTheme {
                MainNavigation(vm, registering, NfcAvailability.READY)
            }
        }
    }

    @After fun close() = cancelViewModel(vm)

    private fun tap(tag: String) {
        compose.onNodeWithTag(tag).performScrollTo().performClick()
    }

    private fun back() {
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
    }

    @Test fun `restored schedules and tags return to controls then home`() {
        compose.onNodeWithTag("tg_controls").performClick()
        tap(TestTags.Home.NAV_SCHEDULES)
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("SCHEDULES").assertIsDisplayed()
        back()
        tap(TestTags.Home.NAV_NFC_TAGS)
        compose.onNodeWithText("NFC TAGS").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithTag(TestTags.Home.NAV_NFC_TAGS).assertIsDisplayed()
        back()
        compose.onNodeWithTag("tg_controls").assertIsDisplayed()
    }

    @Test fun `creating a mode from empty schedules leads back to schedules`() {
        compose.onNodeWithTag("tg_controls").performClick()
        tap(TestTags.Home.NAV_SCHEDULES)
        tap(TestTags.Schedules.ADD)
        compose.onNodeWithTag(TestTags.Modes.ADD).performScrollTo().assertIsDisplayed()
        back()
        compose.onNodeWithText("SCHEDULES").assertIsDisplayed()
        back()
        compose.onNodeWithTag(TestTags.Home.NAV_SCHEDULES).assertIsDisplayed()
    }

    @Test fun `back from Modes respects both entry points`() {
        tap(TestTags.Home.NAV_MODES)
        back()
        compose.onNodeWithTag("tg_controls").performClick()
        tap(TestTags.Home.NAV_MODES)
        back()
        compose.onNodeWithContentDescription("Back to puck").performScrollTo().performClick()
        compose.onNodeWithTag("tg_controls").assertIsDisplayed()
    }

    @Test fun `practice across recreation never changes focus and absorbs the last echo on exit`() {
        val id = "04aabbcc"
        val study = mode("study", "Study", listOf("example.news"), tagIds = listOf(id)).copy(tapToToggle = true)
        compose.runOnIdle {
            vm.importConfig(ConfigManager.ExportData(2, listOf(study), emptyList(), listOf(tag(id, "Desk puck"))))
        }
        val before = vm.appState.value
        val log = vm.statsLog.value
        tap("tap_check_link")
        compose.runOnIdle { scan(id) }
        compose.onNodeWithText("First tap received").assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Desk puck  ·  1 of 3 taps").assertIsDisplayed()
        repeat(2) {
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(2))
            compose.runOnIdle { scan(id) }
            compose.runOnIdle { assertEquals(it + 2, vm.practice.result.count) }
        }
        compose.onNodeWithText("Three taps in a row").assertIsDisplayed()
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(20))
        back()
        compose.runOnIdle { scan(id) }
        compose.runOnIdle {
            assertEquals(null, vm.pendingUnlock.value)
            assertEquals(0, vm.practice.result.count)
            assertEquals(before, vm.appState.value)
            assertEquals(log, vm.statsLog.value)
        }
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(2))
        compose.runOnIdle { scan(id) }
        compose.runOnIdle { assertEquals(setOf("study"), vm.appState.value.activeModes) }
        compose.onNodeWithTag("tap_feedback_dismiss").performClick()
        tap("tap_check_link")
        compose.onNodeWithText("Find your sweet spot").assertIsDisplayed()
        compose.runOnIdle { scan(id) }
        compose.onNodeWithText("First tap received").assertIsDisplayed()
        compose.runOnIdle { assertEquals(setOf("study"), vm.appState.value.activeModes) }
    }

    @Test fun `ten tap comparison survives rotation but clears on Back and absorbs exit echoes`() {
        val id = "04aabbcc"
        val study = mode("study", "Study", listOf("example.news"), tagIds = listOf(id)).copy(tapToToggle = true)
        compose.runOnIdle {
            vm.importConfig(ConfigManager.ExportData(2, listOf(study), emptyList(), listOf(tag(id, "Desk"))))
        }
        val before = vm.appState.value
        tap("tap_check_link")
        tap("trial:open")
        tap("trial:arm")
        compose.runOnIdle { scan(id); scan(id) }
        restoration.emulateSavedInstanceStateRestore()
        compose.runOnIdle {
            assertEquals(1, vm.practice.trial.attempts.size)
            assertEquals(true, vm.practice.trial.active)
        }
        back()
        compose.onNodeWithTag("trial:open").assertExists()
        compose.runOnIdle {
            assertEquals(false, vm.practice.trial.active)
            assertEquals(0, vm.practice.trial.attempts.size)
        }
        back()
        compose.runOnIdle { scan(id) }
        compose.runOnIdle {
            assertEquals(before, vm.appState.value)
            assertEquals(0, vm.taps.responses.value.size)
        }
    }

    @Test fun `tap history ignores stickers and clearing it leaves the session intact`() {
        val id = "04aabbcc"
        val study = mode("study", "Study", listOf("example.news"), tagIds = listOf(id)).copy(tapToToggle = true)
        compose.runOnIdle {
            vm.importConfig(ConfigManager.ExportData(2, listOf(study), emptyList(), listOf(tag(id, "Desk"))))
            scan(id)
        }
        compose.onNodeWithTag("tap_feedback_dismiss").performClick()
        val active = vm.appState.value
        assertEquals(setOf("study"), active.activeModes)
        tap("tap_check_link")
        tap("response:open")
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("1 request · 0 confirmed").assertExists()
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(2))
        compose.runOnIdle { scan(id) }
        tap("response:clear")
        compose.onNodeWithText("No puck taps yet").assertExists()
        back()
        compose.onNodeWithText("Find your sweet spot").assertIsDisplayed()
        back()
        compose.runOnIdle { scan(id) }
        compose.runOnIdle {
            assertEquals(active, vm.appState.value)
            assertEquals(0, vm.taps.responses.value.size)
        }
    }

    @Test fun `returning to pairing preserves the app choice and rejects a delayed practice echo`() {
        val pkg = "com.example.chatter"
        val app = ApplicationProvider.getApplicationContext<Application>()
        val info = android.content.pm.ResolveInfo().apply {
            activityInfo = android.content.pm.ActivityInfo().apply {
                packageName = pkg
                name = "$pkg.MainActivity"
                applicationInfo = android.content.pm.ApplicationInfo().apply {
                    packageName = pkg
                    nonLocalizedLabel = "Chatter"
                }
            }
            nonLocalizedLabel = "Chatter"
        }
        @Suppress("DEPRECATION")
        org.robolectric.Shadows.shadowOf(app.packageManager).addResolveInfoForIntent(
            android.content.Intent(android.content.Intent.ACTION_MAIN)
                .addCategory(android.content.Intent.CATEGORY_LAUNCHER), info)
        tap("tg_setup")
        compose.waitUntil(5000) {
            compose.onAllNodes(androidx.compose.ui.test.hasTestTag("tg_app_$pkg")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("tg_app_$pkg").performClick()
        compose.onNodeWithTag("tg_pair_continue").performClick()
        tap("tap_check_link")
        compose.runOnIdle { scan("") }
        compose.onNodeWithText("Couldn’t read this sticker").assertIsDisplayed()
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(15))
        back()
        compose.runOnIdle {
            assertEquals(true, registering.value)
            scan("04aabbcc")
        }
        compose.runOnIdle {
            assertEquals(0, vm.appState.value.nfcTags.size)
            assertEquals(0, vm.appState.value.modes.size)
        }
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(2))
        compose.runOnIdle { scan("04aabbcc") }
        compose.runOnIdle {
            assertEquals(listOf(pkg), vm.appState.value.modes.single().blockedApps)
            assertEquals("04aabbcc", vm.appState.value.nfcTags.single().id)
            assertEquals(emptySet<String>(), vm.appState.value.activeModes)
        }
    }

    @Test fun `an unreadable tag cannot unlock a mode accepting any sticker`() {
        val mode = mode("study", "Study", listOf("example.news"), tagIds = listOf("ANY"))
        compose.runOnIdle {
            vm.importConfig(ConfigManager.ExportData(2, listOf(mode), emptyList(), emptyList()))
        }
        compose.runOnIdle { vm.activateMode(mode.id) }
        compose.runOnIdle { scan("") }
        compose.onNodeWithText("Couldn’t read this sticker").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(null, vm.pendingUnlock.value)
            assertEquals(setOf("study"), vm.appState.value.activeModes)
        }
    }

    @Test fun `inspection owns the tap across rotation and the next regular tap starts focus`() {
        val id = "04aabbcc"
        val study = mode("study", "Study", listOf("example.news"), tagIds = listOf(id)).copy(tapToToggle = true)
        compose.runOnIdle {
            vm.importConfig(ConfigManager.ExportData(2, listOf(study), emptyList(), listOf(tag(id, "Desk puck"))))
        }
        compose.onNodeWithTag("tg_controls").performClick()
        tap(TestTags.Home.NAV_NFC_TAGS)
        compose.onNodeWithTag(TestTags.NfcTags.REGISTER).performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.runOnIdle {
            assertEquals(true, registering.value)
            scan(id)
        }
        compose.onNodeWithText("TAG ALREADY REGISTERED").assertIsDisplayed()
        compose.onNodeWithTag(TestTags.NfcTags.REGISTER_CANCEL).performClick()
        compose.runOnIdle {
            assertEquals(null, vm.pendingUnlock.value)
            assertEquals(false, registering.value)
            assertEquals(emptySet<String>(), vm.appState.value.activeModes)
            scan(id)
        }
        compose.runOnIdle { assertEquals(setOf("study"), vm.appState.value.activeModes) }
    }

    @Test fun `stopping a puck keeps a second active mode visible and explains it`() {
        val study = mode("study", "Study", listOf("example.news"), tagIds = listOf("a")).copy(tapToToggle = true)
        val work = mode("work", "Work", listOf("example.social"), tagIds = listOf("b"))
        compose.runOnIdle {
            vm.importConfig(ConfigManager.ExportData(2, listOf(study, work), emptyList(),
                listOf(tag("a", "Desk"), tag("b", "Office"))))
        }
        compose.runOnIdle { vm.activateMode(work.id) }
        compose.runOnIdle { vm.handleNfcTag("a") }
        compose.runOnIdle {
            assertEquals(setOf("study", "work"), vm.appState.value.activeModes)
        }
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(2))
        compose.runOnIdle { vm.handleNfcTag("a") }
        compose.onNodeWithText("Checking your changes").assertIsDisplayed()
        compose.onNodeWithText("Puck mode is off").assertDoesNotExist()
        compose.onNodeWithText("Work").performScrollTo().assertIsDisplayed()
        // There is no monitoring service in this test, so never claim success.
        assertEquals(com.andebugulin.nfcguard.ui.puck.TapStage.NEEDS_ACCESS, vm.taps.notice.value?.stage)
        assertEquals(listOf("Work"), vm.taps.notice.value?.remaining)
    }

    @Test fun `review missing permissions opens the checklist directly`() {
        tap(TestTags.Home.SETTINGS)
        compose.onNodeWithText("USAGE ACCESS").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(TestTags.Settings.DONE).performClick()
        compose.onNodeWithTag("tg_controls").assertIsDisplayed()
    }

    private fun reviewSticker(active: Boolean = false) {
        val id = "04aabbcc"
        val study = mode("study", "Study", listOf("example.news"), tagIds = listOf(id)).copy(tapToToggle = true)
        compose.runOnIdle {
            vm.importConfig(ConfigManager.ExportData(2, listOf(study), emptyList(), listOf(tag(id, "Desk"))))
            if (active) vm.activateMode(study.id)
        }
        compose.onNodeWithTag("tg_controls").performClick()
        tap(TestTags.Home.NAV_NFC_TAGS)
        tap("replace:open")
    }

    @Test fun `replace a paired sticker across rotation then lift before starting focus`() {
        reviewSticker()
        val before = vm.appState.value
        val log = vm.statsLog.value
        val next = "04112233"
        compose.runOnIdle { scan(next); scan(next) }
        compose.onNodeWithText("One more tap").assertExists()
        restoration.emulateSavedInstanceStateRestore()
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(2))
        compose.runOnIdle { scan(next) }
        compose.onNodeWithTag("replace:apply").assertExists()
        assertEquals(before, vm.appState.value)
        tap("replace:apply")
        compose.onNodeWithText("Desk is ready").assertExists()
        tap("replace:test")
        restoration.emulateSavedInstanceStateRestore()
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(2))
        compose.runOnIdle { scan("04aabbcc") }
        compose.onNodeWithText("That’s the old sticker").assertExists()
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(2))
        compose.runOnIdle { scan(next); scan(next) }
        compose.onNodeWithText("Desk recognized").assertExists()
        tap("replace:done")
        compose.runOnIdle { scan(next) }
        compose.runOnIdle {
            assertEquals(listOf(tag(next, "Desk")), vm.appState.value.nfcTags)
            assertEquals(listOf(next), vm.appState.value.modes.single().effectiveNfcTagIds)
            assertEquals(true, vm.appState.value.modes.single().tapToToggle)
            assertEquals(emptySet<String>(), vm.appState.value.activeModes)
            assertEquals(log, vm.statsLog.value)
            assertEquals(null, vm.pendingUnlock.value)
            assertEquals(null, vm.replacement.value)
        }
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(2))
        compose.runOnIdle { scan(next) }
        compose.runOnIdle { assertEquals(setOf("study"), vm.appState.value.activeModes) }
    }

    @Test fun `replacing during focus requires protection and Back discards reads`() {
        reviewSticker(active = true)
        val before = vm.appState.value
        compose.onNodeWithTag("replace:challenge").assertExists()
        compose.runOnIdle { scan("04aabbcc") }
        compose.onNodeWithTag("replace:challenge").assertExists()
        back()
        compose.runOnIdle { scan("04aabbcc") }
        compose.runOnIdle {
            assertEquals(before, vm.appState.value)
            assertEquals(setOf("study"), vm.appState.value.activeModes)
            assertEquals(null, vm.replacement.value)
        }
    }

    @Test fun `newly active session prevents saving the stale sticker review`() {
        reviewSticker()
        compose.runOnIdle { scan("04112233") }
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(2))
        compose.runOnIdle { scan("04112233") }
        compose.onNodeWithTag("replace:apply").assertExists()
        compose.runOnIdle { vm.activateMode("study") }
        tap("replace:apply")
        tap("replace:refresh")
        compose.onNodeWithTag("replace:challenge").assertExists()
        assertEquals("04aabbcc", vm.appState.value.nfcTags.single().id)
    }
}
