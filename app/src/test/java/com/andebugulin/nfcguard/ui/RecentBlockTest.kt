package com.andebugulin.nfcguard.ui

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.andebugulin.nfcguard.service.BlockReason
import com.andebugulin.nfcguard.ui.home.BlockReasonCard
import com.andebugulin.nfcguard.ui.home.BlockReviewShortcut
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w320dp-h400dp")
class RecentBlockTest {
    @get:Rule val compose = createComposeRule()

    @Test fun shortcutRevealsTheCurrentReasonAndClosesWhenTheBlockEnds() {
        val reason = mutableStateOf<BlockReason?>(BlockReason("sample", allowList = false,
            causes = listOf(BlockReason.Cause("Study", puck = "Desk puck"))))
        compose.setContent {
            MinimalistTheme { reason.value?.let { BlockReviewShortcut(it, System.currentTimeMillis()) } }
        }
        compose.onNodeWithText("Study · Tap Desk puck to end").assertDoesNotExist()
        compose.onNodeWithTag("block:review").performClick()
        compose.onNodeWithText("Study · Tap Desk puck to end").assertExists()
        compose.runOnIdle { reason.value = null }
        compose.onNodeWithTag("block:review").assertDoesNotExist()
        compose.onNodeWithText("Study · Tap Desk puck to end").assertDoesNotExist()
    }

    @Test fun aSmallScreenCanReadAllReasonsAfterReturningHome() {
        val reason = BlockReason("missing.package", allowList = false,
            causes = listOf(BlockReason.Cause("Study", puck = "Desk puck"), BlockReason.Cause("Wind down")))
        compose.setContent {
            MinimalistTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    BlockReasonCard(reason, System.currentTimeMillis())
                }
            }
        }
        compose.onNodeWithText("Why this app was blocked")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        compose.onNodeWithText("This app is blocked").assertIsDisplayed()
        compose.onNodeWithText("Study · Tap Desk puck to end\nWind down · Until unlocked")
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Each of these modes", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("missing.package", substring = true).assertDoesNotExist()
    }
}
