package com.andebugulin.nfcguard.ui.puck

import android.app.Application
import android.provider.Settings
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.andebugulin.nfcguard.Mode
import com.andebugulin.nfcguard.ui.MinimalistTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h900dp")
class PuckStatusTest {
    @get:Rule val compose = createComposeRule()

    @Test fun waitForTheServiceToStopBeforeInvitingAnotherTap() {
        val checking = mutableStateOf(true)
        val mode = Mode("study", "Study time", listOf("com.example.news"))
        compose.setContent {
            MinimalistTheme {
                PuckStatus(mode, false, NfcAvailability.READY, sticker = "Desk puck", checking = checking.value)
            }
        }
        compose.onNodeWithText("Checking your changes").assertIsDisplayed()
        compose.onNodeWithText("Focus is off").assertDoesNotExist()
        compose.onNodeWithText("Tap Desk puck to focus.").assertDoesNotExist()
        compose.runOnIdle { checking.value = false }
        compose.onNodeWithText("Focus is off").assertIsDisplayed()
        compose.onNodeWithText("Tap Desk puck to focus.").assertIsDisplayed()
    }

    @Test fun pairingOnlyInvitesAScanOnceNfcIsOn() {
        val nfc = mutableStateOf(NfcAvailability.OFF)
        compose.setContent {
            MinimalistTheme { PuckStatus(null, false, nfc.value, pairing = true) }
        }
        compose.onNodeWithText("Ready to scan").assertDoesNotExist()
        compose.onNodeWithText("NFC is off").assertIsDisplayed()
        compose.onNodeWithText("Open NFC settings").performClick()
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertEquals(Settings.ACTION_NFC_SETTINGS, shadowOf(app).nextStartedActivity.action)

        compose.runOnIdle { nfc.value = NfcAvailability.READY }
        compose.onNodeWithText("Ready to scan").assertIsDisplayed()
        compose.onNodeWithText("Open NFC settings").assertDoesNotExist()
    }

    @Test fun missingHardwareDoesNotOfferASettingsSwitch() {
        compose.setContent {
            MinimalistTheme { PuckStatus(null, false, NfcAvailability.UNAVAILABLE, pairing = true) }
        }
        compose.onNodeWithText("NFC unavailable").assertIsDisplayed()
        compose.onNodeWithText("Ready to scan").assertDoesNotExist()
        compose.onNodeWithText("Open NFC settings").assertDoesNotExist()
    }

    @Test fun losingNfcDoesNotHideAnActiveSession() {
        val mode = Mode("focus", "Study time", listOf("example.app"))
        compose.setContent {
            MinimalistTheme { PuckStatus(mode, true, NfcAvailability.UNAVAILABLE, enforcing = true) }
        }
        compose.onNodeWithText("Study time").assertIsDisplayed()
        compose.onNodeWithText("Focus is on").assertIsDisplayed()
        compose.onNodeWithText("Recover access", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Tap your puck to unblock.").assertDoesNotExist()
    }
}
