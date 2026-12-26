package com.andebugulin.nfcguard.ui

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertHasClickAction
import org.junit.Assert.assertEquals
import androidx.test.core.app.ApplicationProvider
import com.andebugulin.nfcguard.data.ConfigManager
import com.andebugulin.nfcguard.testing.cancelViewModel
import com.andebugulin.nfcguard.testing.grantOverlayPermission
import com.andebugulin.nfcguard.testing.mode
import com.andebugulin.nfcguard.testing.resetAppStateRepository
import com.andebugulin.nfcguard.ui.home.HomeScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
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
class HomeScreenTest {

    @get:Rule val compose = createComposeRule()
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private lateinit var vm: GuardianViewModel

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

    private fun show(onNavigate: (Screen) -> Unit = {}) {
        compose.setContent { MinimalistTheme { HomeScreen(viewModel = vm, onNavigate = onNavigate) } }
    }

    @Test fun `controls offer direct destinations and a labeled back action`() {
        val opened = mutableListOf<Screen>()
        show { opened.add(it) }
        compose.onNodeWithText("All controls").assertIsDisplayed()
        listOf(TestTags.Home.NAV_MODES, TestTags.Home.NAV_SCHEDULES, TestTags.Home.NAV_NFC_TAGS,
            TestTags.Home.NAV_STATS).forEach { compose.onNodeWithTag(it).performScrollTo().performClick() }
        compose.onNodeWithContentDescription("Info").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Back to puck").performScrollTo().performClick()
        assertEquals(listOf(Screen.MODES, Screen.SCHEDULES, Screen.NFC_TAGS, Screen.STATS, Screen.INFO, Screen.HOME), opened)
    }

    @Test @Config(qualifiers = "w320dp-h500dp")
    fun `recovery is labeled and reachable on a small phone`() {
        show()
        compose.onNodeWithText("Settings & Permissions").performScrollTo().assertHasClickAction()
        compose.onNodeWithText("Recover access").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("RECOVER ACCESS").assertIsDisplayed()
    }

    @Test fun `renders with modes present`() {
        vm.importConfig(ConfigManager.ExportData(
            1, listOf(mode(id = "m1", name = "Focus")), emptyList(), emptyList()
        ))
        show()
        compose.onNodeWithTag(TestTags.Home.NAV_MODES).assertIsDisplayed().assertHasClickAction()
    }

    @Test fun `an activation request does not claim blocking before service confirmation`() {
        vm.importConfig(ConfigManager.ExportData(
            1, listOf(mode(id = "m1", name = "Focus")), emptyList(), emptyList()
        ))
        vm.activateMode("m1")
        show()
        compose.onNodeWithText("Focus requested").assertIsDisplayed()
        compose.onNodeWithText("1 app selected").assertIsDisplayed()
        compose.onNodeWithText("1 app blocked").assertDoesNotExist()
        compose.onNodeWithText("Focus").assertIsDisplayed()
        compose.onNodeWithTag("tg_active_modes").performClick()
        compose.onNodeWithText("Apps this mode blocks").assertIsDisplayed()
    }
}
