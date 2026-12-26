package com.andebugulin.nfcguard.ui.puck

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.andebugulin.nfcguard.ui.MinimalistTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w320dp-h560dp")
class TapBannerTest {
    @get:Rule val compose = createComposeRule()

    @Test fun endingOneModeNamesTheModeThatRemains() {
        compose.setContent {
            MinimalistTheme { TapBanner(TapNotice(1, TapStage.ENDED, "Study", listOf("Family time")), 1) {} }
        }
        compose.onNodeWithText("Study ended").assertIsDisplayed()
        compose.onNodeWithText("Still active · Family time").assertIsDisplayed()
        compose.onNodeWithText("A new flower in your meadow").assertDoesNotExist()
    }

    @Test fun onlyTheMilestoneCompletionAnnouncesANewVisitor() {
        val sessions = androidx.compose.runtime.mutableIntStateOf(50)
        compose.setContent {
            MinimalistTheme { TapBanner(TapNotice(1, TapStage.ENDED, "Study"), sessions.intValue) {} }
        }
        compose.onNodeWithText("A little fox has moved in").assertIsDisplayed()
        compose.runOnIdle { sessions.intValue++ }
        compose.onNodeWithText("A little fox has moved in").assertDoesNotExist()
        compose.onNodeWithText("A new flower in your meadow").assertDoesNotExist()
    }

    @Test fun missingAccessTakesTheUserToTheChecklist() {
        var opened = 0
        compose.setContent {
            MinimalistTheme { TapBanner(TapNotice(1, TapStage.NEEDS_ACCESS, "Study"), 0) { opened++ } }
        }
        compose.onNodeWithText("Review missing permissions").assertIsDisplayed().performClick()
        assertEquals(1, opened)
    }

    @Test fun aWrongTapGivesTheUserTheStickerNameWithoutClaimingAChange() {
        compose.setContent {
            MinimalistTheme { TapBanner(TapNotice(1, TapStage.WRONG_TAG, "Desk puck"), 0) {} }
        }
        compose.onNodeWithText("Focus hasn’t changed. Try Desk puck.").assertIsDisplayed()
    }
}
