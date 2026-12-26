package com.andebugulin.nfcguard.ui

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.andebugulin.nfcguard.data.ConfigManager
import com.andebugulin.nfcguard.testing.cancelViewModel
import com.andebugulin.nfcguard.testing.grantOverlayPermission
import com.andebugulin.nfcguard.testing.resetAppStateRepository
import com.andebugulin.nfcguard.testing.tag
import com.andebugulin.nfcguard.testing.mode
import com.andebugulin.nfcguard.ui.nfc.NfcTagsScreen
import com.andebugulin.nfcguard.ui.puck.NfcAvailability
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp")
class NfcTagsScreenTest {

    @get:Rule val compose = createComposeRule()
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private lateinit var vm: GuardianViewModel

    private val scanned = mutableStateOf<String?>(null)
    private val registrationMode = mutableStateOf(false)

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        resetAppStateRepository()
        grantOverlayPermission()
        vm = GuardianViewModel(app)
    }

    @After fun tearDown() {
        cancelViewModel(vm)
        Dispatchers.resetMain()
    }

    private fun show(nfc: NfcAvailability = NfcAvailability.READY, onModes: (() -> Unit)? = null) = compose.setContent {
        MinimalistTheme {
            NfcTagsScreen(
                nfc = nfc,
                onModes = onModes,
                viewModel = vm,
                scannedNfcTagId = scanned,
                nfcRegistrationMode = registrationMode,
                onBack = {}
            )
        }
    }

    @Test fun `renders the tags header`() {
        show()
        compose.onNodeWithText("NFC TAGS").assertIsDisplayed()
    }

    @Test fun `shows an empty state when nothing is registered`() {
        show()
        compose.onNodeWithText("Your first tag").assertIsDisplayed()
    }

    @Test fun `offers tag registration`() {
        show()
        compose.onNodeWithText("Register tag").assertIsDisplayed()
    }

    @Test fun `lists a registered tag by name`() {
        vm.importConfig(ConfigManager.ExportData(
            1, emptyList(), emptyList(), listOf(tag(id = "t1", name = "Kitchen Tag"))
        ))
        show()
        compose.onNodeWithText("Kitchen Tag").assertIsDisplayed()
    }

    @Test fun `says when a tag is linked to no modes`() {
        vm.importConfig(ConfigManager.ExportData(
            1, emptyList(), emptyList(), listOf(tag(id = "t1", name = "Kitchen Tag"))
        ))
        show()
        compose.onNodeWithText("Not linked to a mode yet.").assertIsDisplayed()
    }

    @Test fun `leaves registration mode off until asked`() {
        show()
        assertEquals(false, registrationMode.value)
    }

    @Test fun `turning NFC off gives an action without preventing edits`() {
        seedTags(tag("t1", "Desk"))
        show(NfcAvailability.OFF)
        compose.onNodeWithText("Open NFC settings").assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithTag(TestTags.NfcTags.REGISTER).assertDoesNotExist()
        compose.onNodeWithContentDescription("Rename Desk").assertHasClickAction()
    }

    @Test fun `without an NFC reader there is no dead scan action`() {
        show(NfcAvailability.UNAVAILABLE)
        compose.onNodeWithText("NFC unavailable").assertIsDisplayed()
        compose.onNodeWithTag(TestTags.NfcTags.REGISTER).assertDoesNotExist()
        compose.onNodeWithText("Open NFC settings").assertDoesNotExist()
    }

    @Test fun `a first tag leads to mode creation`() {
        seedTags(tag("t1", "Kitchen"))
        var visits = 0
        show(onModes = { visits++ })
        compose.onNodeWithText("Create a mode to choose what your tags unlock.").performClick()
        assertEquals(1, visits)
    }

    @Test fun `a scan identifies the existing sticker and leaves the running mode alone`() {
        val id = "1234567890123456"
        val study = mode(tagIds = listOf(id)).copy(tapToToggle = true)
        vm.importConfig(ConfigManager.ExportData(1, listOf(study), emptyList(), listOf(tag(id, "Desk"))))
        vm.activateMode(study.id)
        show()
        compose.onNodeWithText("Tap to end focus").assertIsDisplayed()
        compose.onNodeWithTag(TestTags.NfcTags.REGISTER).performClick()
        compose.runOnIdle {
            assertEquals(true, registrationMode.value)
            scanned.value = id
        }
        inDialog("Desk").assertIsDisplayed()
        compose.onNodeWithTag(TestTags.NfcTags.REGISTER_CONFIRM).assertIsNotEnabled()
        compose.onNodeWithText(id, substring = true).assertDoesNotExist()
        compose.onNodeWithTag(TestTags.NfcTags.REGISTER_CANCEL).performClick()
        compose.runOnIdle {
            assertEquals(false, registrationMode.value)
            assertEquals(null, scanned.value)
            assertEquals(setOf(study.id), vm.appState.value.activeModes)
        }
    }

    @Test fun `dedicated pucks consume the tap even when a wildcard mode is active`() {
        val focus = mode("m1", "Focus", tagIds = listOf("t1")).copy(tapToToggle = true)
        val sleep = mode("m2", "Sleep", tagIds = listOf("ANY"))
        vm.importConfig(ConfigManager.ExportData(1, listOf(focus, sleep), emptyList(), listOf(tag("t1", "Desk"))))
        vm.activateMode("m2")
        show()
        compose.onNodeWithText("Tap to start focus").assertIsDisplayed()
        compose.onNodeWithText("Focus · toggles focus").assertIsDisplayed()
        compose.onNodeWithText("Sleep · accepts any tag").assertDoesNotExist()
        compose.onNodeWithTag(TestTags.NfcTags.linkModes("t1")).performClick()
        compose.onNodeWithTag(TestTags.NfcTags.linkOption("m1")).assertIsNotEnabled()
        compose.onNodeWithTag(TestTags.NfcTags.LINK_SAVE).assertIsNotEnabled()
    }

    @Test fun `scanning a saved sticker can locate it in a long list`() {
        seedTags(*(1..20).map { tag("id$it", "Sticker $it") }.toTypedArray())
        show()
        compose.onNodeWithTag(TestTags.NfcTags.REGISTER).performClick()
        compose.runOnIdle { scanned.value = "id20" }
        inDialog("View tag").performClick()
        compose.onNodeWithTag(TestTags.NfcTags.card("id20")).assertIsDisplayed()
    }

    @Test fun `a sticker can reach modes if every existing mode has a dedicated puck`() {
        val focus = mode("m1", "Focus", tagIds = listOf("t1")).copy(tapToToggle = true)
        val tags = listOf(tag("t1", "Desk"), tag("t2", "Kitchen"))
        vm.importConfig(ConfigManager.ExportData(1, listOf(focus), emptyList(), tags))
        var visits = 0
        show(onModes = { visits++ })
        compose.onNodeWithTag(TestTags.NfcTags.linkModes("t2")).performClick()
        compose.onNodeWithTag(TestTags.NfcTags.linkOption("m1")).assertIsNotEnabled()
        inDialog("Manage modes").performClick()
        assertEquals(1, visits)
        assertEquals(listOf("t1"), vm.appState.value.modes.single().effectiveNfcTagIds)
    }

    @Test fun `an unlinked tag can still unlock a wildcard mode with its break limit`() {
        val mode = mode("m1", "Work", tagIds = listOf("ANY"), limits = mapOf("ANY" to 20L))
        vm.importConfig(ConfigManager.ExportData(1, listOf(mode), emptyList(), listOf(tag("t1", "Desk"))))
        vm.activateMode("m1")
        show()
        compose.onNodeWithText("Tap to unlock").assertIsDisplayed()
        compose.onNodeWithText("Work · accepts any tag").assertIsDisplayed()
        compose.onNodeWithText("Breaks up to 20 min").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w320dp-h500dp")
    fun `a narrow phone can link a mode and warns before removing the final tag`() {
        vm.importConfig(ConfigManager.ExportData(1, listOf(mode()), emptyList(), listOf(tag("t1", "Desk"))))
        show()
        fun openAndToggle() {
            compose.onNodeWithTag(TestTags.NfcTags.linkModes("t1")).performScrollTo().performClick()
            compose.onNodeWithTag(TestTags.NfcTags.linkOption("m1")).performScrollTo().performClick()
        }
        openAndToggle()
        compose.onNodeWithTag(TestTags.NfcTags.LINK_SAVE).performClick()
        compose.onNodeWithText("Focus · unlocks only").assertIsDisplayed()
        openAndToggle()
        compose.onNodeWithText("Removing the last tag", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(TestTags.NfcTags.LINK_CANCEL).performClick()
        assertEquals(listOf("t1"), vm.appState.value.modes.single().effectiveNfcTagIds)
    }

    // Text input branches live in DialogFlowsEndToEndTest on a dedicated device.
    private fun showManualClock() {
        compose.mainClock.autoAdvance = false
        show()
        settle()
    }

    private fun settle() = repeat(4) { compose.mainClock.advanceTimeByFrame() }

    private fun inDialog(text: String) =
        compose.onAllNodes(hasAnyAncestor(isDialog()) and hasText(text)).onFirst()

    private fun seedTags(vararg tags: com.andebugulin.nfcguard.NfcTag) =
        vm.importConfig(ConfigManager.ExportData(1, emptyList(), emptyList(), tags.toList()))

    @Test fun `deleting a tag removes it`() {
        seedTags(tag(id = "t1", name = "Desk key"))
        showManualClock()
        compose.onNodeWithTag(TestTags.NfcTags.delete("t1")).performClick()
        settle()

        inDialog("DELETE").performClick()
        settle()

        assertEquals(emptyList<String>(), vm.appState.value.nfcTags.map { it.id })
    }

    @Test fun `cancelling a delete keeps the tag`() {
        seedTags(tag(id = "t1", name = "Desk key"))
        showManualClock()
        compose.onNodeWithTag(TestTags.NfcTags.delete("t1")).performClick()
        settle()

        inDialog("CANCEL").performClick()
        settle()

        assertEquals(listOf("t1"), vm.appState.value.nfcTags.map { it.id })
    }
}
