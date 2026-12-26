package com.andebugulin.nfcguard.ui

import android.app.Application
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.andebugulin.nfcguard.BlockMode
import com.andebugulin.nfcguard.Mode
import com.andebugulin.nfcguard.testing.mode
import com.andebugulin.nfcguard.testing.tag
import com.andebugulin.nfcguard.ui.TestTags
import com.andebugulin.nfcguard.ui.modes.ModeEditorScreen
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The editor is where a mode's polarity and tag locks are set — the two
 * settings that decide what `StateSyncer` later hands the service.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h1600dp")
class ModeEditorScreenTest {

    @get:Rule val compose = createComposeRule()

    private val app: Application get() = ApplicationProvider.getApplicationContext()

    private var savedApps: List<String>? = null
    private var savedBlockMode: BlockMode? = null

    /**
     * The picker lists whatever answers a LAUNCHER query, so the device's app
     * list has to be seeded. Robolectric's package manager reports none by
     * default, which would leave the picker legitimately empty.
     */
    private val CHATTER = "com.example.chatter"
    private val NOTES = "com.example.notes"
    private val SETTINGS = "com.android.settings"

    @Before fun installApps() {
        installLauncherApp("com.example.chatter", "Chatter")
        installLauncherApp("com.example.notes", "Notes")
        installLauncherApp(app.packageName, "Touch Grass")
        // A critical app that the picker must refuse to offer.
        installLauncherApp("com.android.settings", "Settings")
    }

    private fun installLauncherApp(pkg: String, label: String) {
        val resolveInfo = ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                packageName = pkg
                name = "$pkg.MainActivity"
                applicationInfo = ApplicationInfo().apply {
                    packageName = pkg
                    nonLocalizedLabel = label
                }
            }
            nonLocalizedLabel = label
        }
        shadowOf(app.packageManager).addResolveInfoForIntent(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
            resolveInfo
        )
    }

    private fun show(
        m: com.andebugulin.nfcguard.Mode = mode(id = "m1", name = "Focus", apps = emptyList()),
        tags: List<com.andebugulin.nfcguard.NfcTag> = listOf(tag(id = "t1", name = "Desk")),
        onSave: (Mode) -> Unit = { savedApps = it.blockedApps; savedBlockMode = it.blockMode }
    ) = compose.setContent {
        MinimalistTheme {
            ModeEditorScreen(
                mode = m,
                availableNfcTags = tags,
                allModes = listOf(m),
                onBack = {},
                onSave = onSave
            )
        }
    }

    @Test fun `renders the editor for a mode`() {
        show()
        compose.waitForIdle()
        compose.onNodeWithText("Block").assertIsDisplayed()
    }

    @Test fun `offers both blocking polarities`() {
        show()
        compose.waitForIdle()
        compose.onNodeWithText("Block").assertIsDisplayed()
        compose.onNodeWithText("Allow only").assertIsDisplayed()
    }

    @Test fun `surfaces the NFC tag lock section`() {
        show()
        compose.waitForIdle()
        compose.onNodeWithText("NFC TAG LOCK").assertIsDisplayed()
    }

    @Test fun `renders an allowlist mode without crashing`() {
        show(m = mode(id = "m2", name = "Allowlist", blockMode = BlockMode.ALLOW_SELECTED))
        compose.waitForIdle()
        compose.onNodeWithText("Allow only").assertIsDisplayed()
    }

    @Test fun `tap to toggle needs an exact tag and selecting another replaces the first`() {
        var savedTags: List<String>? = null
        var savedToggle = false
        show(
            m = mode(id = "m1", name = "Focus", apps = listOf(CHATTER), tagIds = listOf("ANY")),
            tags = listOf(tag(id = "t1", name = "Desk"), tag(id = "t2", name = "Door")),
            onSave = { savedTags = it.nfcTagIds; savedToggle = it.tapToToggle }
        )

        tapTag(TestTags.ModeEditor.TAP_TO_TOGGLE)
        compose.onNodeWithTag(TestTags.ModeEditor.SAVE).assertIsNotEnabled()
        tap("Desk")
        compose.onNodeWithTag(TestTags.ModeEditor.SAVE).assertIsEnabled()
        tap("Door")
        tapTag(TestTags.ModeEditor.SAVE)
        assertEquals(listOf("t2"), savedTags)
        assertEquals(true, savedToggle)
    }

    // ---------------- the app picker ----------------
    //
    // Everything below was previously untested: the suite asserted the editor
    // rendered, not that an app could actually be chosen. The picker loads
    // off the main thread, so the list has
    // to be waited for rather than assumed.

    private fun awaitPicker() {
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasTestTag(TestTags.ModeEditor.appRow(CHATTER)))
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun tapTag(tag: String) {
        compose.onAllNodes(hasTestTag(tag)).onFirst().performClick()
        compose.waitForIdle()
    }

    private fun tap(text: String) {
        compose.onAllNodesWithText(text).onFirst().performClick()
        compose.waitForIdle()
    }

    private fun search(query: String) {
        compose.onNodeWithTag(TestTags.ModeEditor.SEARCH).performTextInput(query)
        compose.waitForIdle()
    }

    @Test fun `lists the installed apps`() {
        show()
        awaitPicker()

        compose.onNodeWithTag(TestTags.ModeEditor.appRow(CHATTER)).assertIsDisplayed()
        compose.onNodeWithTag(TestTags.ModeEditor.appRow(NOTES)).assertIsDisplayed()
    }

    /** Blocking Settings would trap the user out of the system UI they need. */
    @Test fun `never offers a critical system app`() {
        show()
        awaitPicker()

        compose.onAllNodes(hasTestTag(TestTags.ModeEditor.appRow(SETTINGS))).assertCountEquals(0)
        compose.onAllNodes(hasTestTag(TestTags.ModeEditor.appRow(app.packageName))).assertCountEquals(0)
    }

    @Test fun `search narrows the list`() {
        show()
        awaitPicker()

        search("Notes")

        compose.onNodeWithTag(TestTags.ModeEditor.appRow(NOTES)).assertIsDisplayed()
        compose.onAllNodes(hasTestTag(TestTags.ModeEditor.appRow(CHATTER))).assertCountEquals(0)
    }

    @Test fun `search ignores case`() {
        show()
        awaitPicker()

        search("cHaT")

        compose.onNodeWithTag(TestTags.ModeEditor.appRow(CHATTER)).assertIsDisplayed()
    }

    @Test fun `selected filter shows each app once and remains usable when cleared`() {
        show()
        awaitPicker()
        tapTag(TestTags.ModeEditor.appRow(CHATTER))
        compose.onAllNodes(hasTestTag(TestTags.ModeEditor.appRow(CHATTER))).assertCountEquals(1)
        compose.onNodeWithTag(TestTags.ModeEditor.appRow(CHATTER)).assertIsOn()
        tap("Selected (1)")
        compose.onNodeWithTag(TestTags.ModeEditor.appRow(NOTES)).assertDoesNotExist()
        tapTag(TestTags.ModeEditor.appRow(CHATTER))
        compose.onNodeWithText("No apps selected. Open All apps to choose some.").assertIsDisplayed()
        tap("All apps")
        compose.onNodeWithTag(TestTags.ModeEditor.appRow(NOTES)).assertIsDisplayed()
    }

    @Test fun `a wildcard limit inherited by a paired tag warns before saving`() {
        show(mode(id = "m1", name = "Study", apps = listOf(CHATTER),
            tagIds = listOf("t1"), limits = mapOf("ANY" to 15L)))
        awaitPicker()
        compose.onAllNodesWithText("15M").assertCountEquals(2)
        tapTag(TestTags.ModeEditor.SAVE)
        compose.onNodeWithText("NO PERMANENT UNLOCK").assertIsDisplayed()
        assertEquals(null, savedApps)
    }

    @Test fun `a selection can be removed even if its app is no longer installed`() {
        show(mode(id = "m1", name = "Study", apps = listOf(CHATTER, "example.removed")))
        awaitPicker()
        tap("Selected (2)")
        compose.onNodeWithText("Unavailable on this phone").assertIsDisplayed()
        tapTag("mode:remove:example.removed")
        tapTag(TestTags.ModeEditor.SAVE)
        assertEquals(listOf(CHATTER), savedApps)
    }

    @Test fun `restoring an unfinished draft keeps both the policy and selected apps`() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            MinimalistTheme {
                ModeEditorScreen(
                    mode = mode(id = "m1", name = "Study", apps = emptyList()),
                    availableNfcTags = emptyList(),
                    onBack = {},
                    onSave = { savedApps = it.blockedApps; savedBlockMode = it.blockMode }
                )
            }
        }
        awaitPicker()
        tap("Allow only")
        tapTag(TestTags.ModeEditor.appRow(NOTES))
        restoration.emulateSavedInstanceStateRestore()
        awaitPicker()
        compose.onNodeWithText("Allow only").assertIsSelected()
        compose.onNodeWithTag(TestTags.ModeEditor.appRow(NOTES)).assertIsOn()
        tapTag(TestTags.ModeEditor.SAVE)
        assertEquals(listOf(NOTES), savedApps)
        assertEquals(BlockMode.ALLOW_SELECTED, savedBlockMode)
    }

    @Test fun `selection policy explains the effect before saving`() {
        show()
        awaitPicker()
        compose.onNodeWithText("Block").assertIsSelected()
        tap("Allow only")
        compose.onNodeWithText("Allow only").assertIsSelected()
        compose.onNodeWithText("Only selected apps and essential system apps will be available.").assertIsDisplayed()
    }

    @Test fun `a private reminder can be saved without relaxing a block`() {
        var saved: Mode? = null
        show(mode(apps = listOf(CHATTER)), onSave = { saved = it })
        tapTag("mode:focus-options")
        compose.onNodeWithTag("mode:gentle").assertIsOff()
        compose.onNodeWithTag("mode:intention").performTextInput("  Finish this chapter.  ")
        tapTag(TestTags.ModeEditor.SAVE)
        assertEquals("Finish this chapter.", saved?.intention)
        assertEquals(false, saved?.gentle)
    }

    @Test fun `gentle focus and the note survive restoring an unfinished edit`() {
        val restoration = StateRestorationTester(compose)
        var saved: Mode? = null
        restoration.setContent {
            MinimalistTheme {
                ModeEditorScreen(mode(apps = listOf(CHATTER)), emptyList(), onBack = {}, onSave = { saved = it })
            }
        }
        tapTag("mode:focus-options")
        tapTag("mode:gentle")
        compose.onNodeWithTag("mode:intention").performTextInput("Read a page")
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("mode:gentle").assertIsOn()
        tapTag(TestTags.ModeEditor.SAVE)
        assertEquals(true, saved?.gentle)
        assertEquals("Read a page", saved?.intention)
    }

    @Test fun `switching to allow only clears gentle and keeps the reminder`() {
        var saved: Mode? = null
        show(mode(apps = listOf(CHATTER)).copy(gentle = true, intention = "Wind down"), onSave = { saved = it })
        tapTag("mode:focus-options")
        tap("Allow only")
        compose.onNodeWithTag("mode:gentle").assertDoesNotExist()
        tapTag(TestTags.ModeEditor.SAVE)
        assertEquals(false, saved?.gentle)
        assertEquals("Wind down", saved?.intention)
    }

    @Test fun `a mode with no apps cannot be saved`() {
        show()
        awaitPicker()

        compose.onNodeWithText("Select at least one app to save this mode").assertIsDisplayed()
        compose.onNodeWithTag(TestTags.ModeEditor.SAVE).assertIsNotEnabled()
    }

    @Test fun `choosing an app enables saving and lists it as selected`() {
        show()
        awaitPicker()

        tapTag(TestTags.ModeEditor.appRow(CHATTER))

        compose.onNodeWithText("Selected (1)").assertIsDisplayed()
        compose.onNodeWithTag(TestTags.ModeEditor.SAVE).assertIsEnabled()
    }

    @Test fun `an app can be deselected again`() {
        show()
        awaitPicker()
        tapTag(TestTags.ModeEditor.appRow(CHATTER))
        compose.onNodeWithText("Selected (1)").assertIsDisplayed()

        tapTag(TestTags.ModeEditor.appRow(CHATTER))

        compose.onAllNodesWithText("Selected (1)").assertCountEquals(0)
        compose.onNodeWithTag(TestTags.ModeEditor.SAVE).assertIsNotEnabled()
    }

    @Test fun `saving reports the chosen apps by package name`() {
        show()
        awaitPicker()
        tapTag(TestTags.ModeEditor.appRow(CHATTER))

        tapTag(TestTags.ModeEditor.SAVE)

        assertEquals(listOf("com.example.chatter"), savedApps)
    }

    @Test fun `several apps can be chosen at once`() {
        show()
        awaitPicker()

        tapTag(TestTags.ModeEditor.appRow(CHATTER))
        tapTag(TestTags.ModeEditor.appRow(NOTES))
        tapTag(TestTags.ModeEditor.SAVE)

        assertEquals(
            listOf("com.example.chatter", "com.example.notes"),
            savedApps?.sorted()
        )
    }

    @Test fun `a mode saves as a blocklist by default`() {
        show()
        awaitPicker()
        tapTag(TestTags.ModeEditor.appRow(CHATTER))

        tapTag(TestTags.ModeEditor.SAVE)

        assertEquals(BlockMode.BLOCK_SELECTED, savedBlockMode)
    }

    /** The polarity decides whether the picked apps are the blocked set or the only allowed one. */
    @Test fun `switching to ALLOW ONLY saves the opposite polarity`() {
        show()
        awaitPicker()
        tapTag(TestTags.ModeEditor.appRow(CHATTER))

        tap("Allow only")
        tapTag(TestTags.ModeEditor.SAVE)

        assertEquals(BlockMode.ALLOW_SELECTED, savedBlockMode)
    }

    @Test fun `an existing mode opens with its apps already selected`() {
        show(m = mode(id = "m1", name = "Focus", apps = listOf("com.example.chatter")))
        awaitPicker()

        compose.onNodeWithText("Selected (1)").assertIsDisplayed()
        compose.onNodeWithTag(TestTags.ModeEditor.SAVE).assertIsEnabled()
    }
}
