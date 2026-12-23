package com.andebugulin.nfcguard.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.andebugulin.nfcguard.NfcTag
import com.andebugulin.nfcguard.ui.home.RecoverAccessDialog
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h800dp")
class RecoverAccessDialogTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `choosing a lost tag only changes the preview and cancel does not recover`() {
        var confirms = 0
        var cancels = 0
        compose.setContent {
            var tags by remember { mutableStateOf(emptySet<String>()) }
            MinimalistTheme {
                RecoverAccessDialog(
                    activeModeCount = 1,
                    nfcTags = listOf(NfcTag("desk", "Desk puck")),
                    selectedTags = tags,
                    onTagToggle = { id -> tags = if (id in tags) tags - id else tags + id },
                    onDismiss = { cancels++ },
                    onConfirm = { confirms++ }
                )
            }
        }
        compose.onNodeWithText("RECOVER ACCESS").assertIsDisplayed()
        compose.onNodeWithText("TURN OFF MODES").assertIsDisplayed()
        compose.onNodeWithTag(TestTags.Emergency.lostTag("desk")).performClick()
        compose.onNodeWithTag(TestTags.Emergency.TAG_SELECTION_CONFIRM).assertIsDisplayed()
        compose.onNodeWithTag(TestTags.Emergency.TAG_SELECTION_CANCEL).performClick()
        compose.runOnIdle {
            assertEquals(0, confirms)
            assertEquals(1, cancels)
        }
    }
}
