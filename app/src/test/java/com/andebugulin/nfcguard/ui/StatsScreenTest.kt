package com.andebugulin.nfcguard.ui

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.andebugulin.nfcguard.data.StatsRepository
import com.andebugulin.nfcguard.testing.cancelViewModel
import com.andebugulin.nfcguard.testing.grantOverlayPermission
import com.andebugulin.nfcguard.testing.resetAppStateRepository
import com.andebugulin.nfcguard.ui.stats.StatsScreen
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
@Config(qualifiers = "w360dp-h800dp")
class StatsScreenTest {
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

    @Test fun `shows both weeks and current counts in the redesigned chart`() {
        StatsRepository.getInstance(app).apply {
            recordBlockedAttempt("com.example.testapp")
            recordBlockedAttempt("com.example.testapp")
            recordNfcUnlock()
            recordRecovery()
        }
        compose.setContent { MinimalistTheme { StatsScreen(viewModel = vm, onBack = {}) } }
        listOf("STATS", "LAST WEEK", "THIS WEEK", "STOPPED 2", "TAG UNLOCKS 1", "EMERGENCY 1")
            .forEach { compose.onNodeWithText(it).assertIsDisplayed() }
    }
}
