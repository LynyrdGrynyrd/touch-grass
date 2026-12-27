package com.andebugulin.nfcguard.ui

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.andebugulin.nfcguard.data.AppStateRepository
import com.andebugulin.nfcguard.data.StatsRepository
import com.andebugulin.nfcguard.testing.resetAppStateRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h800dp")
class StorageRecoveryPromptTest {
    @get:Rule val compose = createComposeRule()
    private val enabled = mutableStateOf(true)
    private val replaced = mutableListOf<String>()
    private lateinit var config: AppStateRepository

    @Before fun showBothWarnings() {
        resetAppStateRepository()
        // Simulate two decode failures and intercept commits before they reach storage.
        val context = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                val empty = super.getSharedPreferences(name, mode)
                return object : SharedPreferences by empty {
                    override fun getString(key: String?, defValue: String?) = "invalid"
                    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor by empty.edit() {
                        override fun commit() = replaced.add(name)
                        override fun apply() { error("Unexpected write") }
                    }
                }
            }
        }
        config = AppStateRepository.getInstance(context)
        StatsRepository.getInstance(context)
        compose.setContent { MinimalistTheme { StorageRecoveryPrompt(enabled.value) } }
    }

    @After fun reset() = resetAppStateRepository()

    @Test fun cancelAndKeepBothDeferEachWarningAcrossHomeInterruptions() {
        compose.onNodeWithText("Earlier settings unavailable").assertIsDisplayed()
        compose.onNodeWithTag("storage:review").performClick()
        compose.onNodeWithText("Replace old settings?").assertIsDisplayed()
        compose.onNodeWithTag("storage:cancel").performClick()
        compose.onNodeWithTag("storage:replace").assertDoesNotExist()
        compose.onNodeWithTag("storage:keep").performClick()
        compose.onNodeWithText("Earlier progress unavailable").assertIsDisplayed()
        compose.runOnIdle { enabled.value = false }
        compose.onNodeWithTag("storage:keep").assertDoesNotExist()
        compose.runOnIdle { enabled.value = true }
        compose.onNodeWithText("Earlier progress unavailable").assertIsDisplayed()
        compose.onNodeWithTag("storage:keep").performClick()
        compose.onNodeWithTag("storage:review").assertDoesNotExist()
        assertTrue(replaced.isEmpty())
    }

    @Test fun resolvingSettingsWhileReviewingNeverConfirmsProgress() {
        compose.onNodeWithTag("storage:review").performClick()
        compose.onNodeWithTag("storage:replace").assertIsDisplayed()
        // Await the repository transition directly so the next assertion cannot race a save.
        assertTrue(runBlocking { config.replaceUnreadableOriginal() })
        compose.onNodeWithText("Earlier progress unavailable").assertIsDisplayed()
        compose.onNodeWithTag("storage:replace").assertDoesNotExist()
        compose.onNodeWithTag("storage:review").performClick()
        compose.onNodeWithText("Replace old progress?").assertIsDisplayed()
        compose.onNodeWithTag("storage:cancel").performClick()
        compose.onNodeWithTag("storage:keep").assertIsDisplayed()
        assertEquals(listOf("guardian_prefs"), replaced)
    }
}
