package com.andebugulin.nfcguard.ui

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.data.StatsRepository
import com.andebugulin.nfcguard.ui.home.MeadowCode
import com.andebugulin.nfcguard.ui.home.MeadowJournal
import com.andebugulin.nfcguard.ui.home.MeadowOptions
import com.andebugulin.nfcguard.ui.puck.*
import com.andebugulin.nfcguard.testing.resetAppStateRepository
import org.junit.Before
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w320dp-h540dp")
class MeadowJournalTest {
    @get:Rule val compose = createComposeRule()
    @Before fun freshState() = resetAppStateRepository()
    @After fun discardState() = resetAppStateRepository()

    @Test fun discoveriesReplayEarnedScenesWithoutChangingProgress() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val preferences = MeadowPreferences(app)
        val stats = StatsRepository.getInstance(app)
        stats.restoreMeadowProgress(365)
        val before = stats.log.value
        compose.setContent { MinimalistTheme { MeadowJournal(365, preferences) {} } }
        for (n in listOf(13, 25, 50, 365)) {
            compose.onNodeWithTag("meadow:discovery:$n").performScrollTo().performClick()
            compose.onNodeWithTag("meadow:preview:$n").assertExists()
            compose.onNodeWithTag("meadow:light").performScrollTo().performClick()
            compose.onNodeWithText(app.getString(R.string.meadow_revisit_day)).assertExists()
            compose.onNodeWithTag("meadow:close_preview").performScrollTo().performClick()
            compose.onNodeWithTag("meadow:preview:$n").assertDoesNotExist()
        }
        assertEquals(before, stats.log.value)
    }

    @Test fun countCodesRejectOverflowsTyposAndMissingZeros() {
        for (count in listOf(1, 7, 12, 50, 365, 9999, 10000, Int.MAX_VALUE)) {
            val code = MeadowCode.encode(count)
            assertEquals(count, MeadowCode.decode(code))
            assertEquals(count, MeadowCode.decode(code.chunked(3).joinToString(" ")))
            for (i in code.indices) {
                val changed = code.toCharArray()
                changed[i] = if (code[i] == '9') '0' else code[i] + 1
                assertNull(MeadowCode.decode(String(changed)))
            }
        }
        listOf("000098", "214748364800", "-01245", "ABC123", "0.0025", "  ", "0".repeat(50),
            MeadowCode.encode(25).trimStart('0')).forEach { assertNull(MeadowCode.decode(it)) }
    }

    @Test fun localizedDigitsAndPastedSpacingKeepEveryDigitAndBothChecks() {
        for (count in listOf(1, 25, 9999, 10000, Int.MAX_VALUE)) {
            val code = MeadowCode.encode(count)
            for (zero in listOf('０', '٠', '۰', '०')) {
                val local = code.map { zero + it.digitToInt() }.joinToString("")
                val spaced = local.chunked(3).joinToString("\u202f")
                assertEquals(count, MeadowCode.decode("\n$spaced\u00a0\t"))
                assertNull(MeadowCode.decode(zero + local))
                assertNull(MeadowCode.decode(local.dropLast(1) + (if (local.last() == zero) '1' else '0')))
            }
        }
        val code = MeadowCode.encode(25)
        assertNull(MeadowCode.decode(code.replace("0", "Ｏ")))
        assertNull(MeadowCode.decode(code.chunked(3).joinToString("-")))
        assertNull(MeadowCode.decode(code.padEnd(MeadowCode.MAX_INPUT + 1)))
    }

    @Test fun transferErrorsKeepFocusAndTellTheReaderWhatToFix() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val preferences = MeadowPreferences(app)
        compose.setContent { MinimalistTheme { MeadowJournal(0, preferences) {} } }
        compose.onNodeWithTag("meadow:transfer").performScrollTo().performClick()
        val field = compose.onNodeWithTag("meadow:code")
        for ((input, reason) in listOf(
            "123" to R.string.meadow_code_length,
            "000X55" to R.string.meadow_digits_only,
            "000055" to R.string.meadow_invalid,
            MeadowCode.encode(1).padEnd(MeadowCode.MAX_INPUT) + "123" to R.string.meadow_code_length
        )) {
            field.performScrollTo().performTextReplacement(input)
            field.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error)).performImeAction()
            field.assertIsFocused().assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, app.getString(reason)))
            compose.onNodeWithText(app.getString(reason)).assertIsDisplayed()
            compose.onNodeWithTag("meadow:restore").assertDoesNotExist()
        }
    }

    @Test fun equalOrOlderTransfersCanBeCorrectedOrFinishedWithoutKeepingADraft() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val preferences = MeadowPreferences(app)
        val stats = StatsRepository.getInstance(app)
        stats.restoreMeadowProgress(50)
        val before = stats.log.value
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                MinimalistTheme { MeadowJournal(50, preferences) {} }
            }
        }
        fun item(tag: String) = compose.onNodeWithTag("meadow:$tag").performScrollTo().assertIsDisplayed()
        fun tap(tag: String) = item(tag).assertHeightIsAtLeast(48.dp).performClick()
        for (count in listOf(25, 50)) {
            tap("transfer")
            item("review").assertIsNotEnabled()
            val code = MeadowCode.encode(count).map { '０' + it.digitToInt() }.chunked(3)
                .joinToString("\u00a0") { it.joinToString("") }
            item("code").performTextReplacement(code)
            tap("review")
            compose.onNodeWithTag("meadow:restore").assertDoesNotExist()
            compose.onNodeWithText(app.getString(R.string.meadow_preserved)).assertIsDisplayed()
            item("cancel").assertTextEquals(app.getString(R.string.meadow_edit_code)).performClick()
            item("code").assertTextEquals(code)
            tap("review")
            tap("done")
            assertEquals(before, stats.log.value)
        }
        tap("transfer")
        item("review").assertIsNotEnabled()
    }

    @Test fun restoringProgressPreservesActivityAndNeverAddsOrDropsSessions() {
        val stats = StatsRepository.getInstance(ApplicationProvider.getApplicationContext<Application>())
        stats.recordBlockedAttempt("sample.app")
        stats.recordRecovery()
        stats.recordPuckCompletion()
        val before = stats.log.value
        stats.restoreMeadowProgress(49)
        stats.restoreMeadowProgress(49)
        stats.recordPuckCompletion()
        stats.restoreMeadowProgress(49)
        stats.restoreMeadowProgress(-1)
        assertEquals(before.copy(completedPuckSessions = 50), stats.log.value)
        stats.restoreMeadowProgress(Int.MAX_VALUE)
        stats.recordPuckCompletion()
        assertEquals(before.copy(completedPuckSessions = Int.MAX_VALUE), stats.log.value)
    }

    @Test fun journalShowsEarnedScenesAndWaitsForConfirmationAfterRotationAtLargeText() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val preferences = MeadowPreferences(app)
        val stats = StatsRepository.getInstance(app)
        stats.restoreMeadowProgress(5)
        val before = stats.log.value
        val restore = StateRestorationTester(compose)
        restore.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                val count = stats.log.collectAsState().value.completedPuckSessions
                MinimalistTheme { MeadowOptions(preferences, count) {} }
            }
        }
        fun item(tag: String) = compose.onNodeWithTag("meadow:$tag").performScrollTo().assertIsDisplayed()
        fun tap(tag: String) = item(tag).assertHeightIsAtLeast(48.dp).performClick()
        tap("journal")
        compose.onNodeWithText("A white hare").assertExists()
        compose.onNodeWithText("A little fox has moved in").assertDoesNotExist()
        tap("transfer")
        item("code").performTextReplacement("000055")
        tap("review")
        compose.onNodeWithText("Check every digit", substring = true).assertExists()
        item("code").performTextReplacement(MeadowCode.encode(50))
        tap("review")
        tap("cancel")
        assertEquals(before, stats.log.value)
        tap("review")
        restore.emulateSavedInstanceStateRestore()
        assertEquals(before, stats.log.value)
        tap("restore")
        tap("done")
        compose.onNodeWithText("A little fox has moved in").assertExists()
        compose.onNodeWithText("A lantern bridge spans your creek").assertDoesNotExist()
        assertEquals(before.copy(completedPuckSessions = 50), stats.log.value)
        tap("transfer")
        item("code").performTextReplacement(MeadowCode.encode(25))
        tap("review")
        compose.onNodeWithTag("meadow:restore").assertDoesNotExist()
        compose.onNodeWithText("Your meadow is already", substring = true).assertExists()
        assertEquals(50, stats.log.value.completedPuckSessions)
    }

    @Test fun unearnedDiscoveriesAreHiddenAndTransfersAvailableOnANewPhone() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val preferences = MeadowPreferences(app)
        compose.setContent { MinimalistTheme { MeadowOptions(preferences, 0) {} } }
        compose.onNodeWithTag("meadow:journal").performScrollTo().performClick()
        compose.onNodeWithText("Finish a focus session", substring = true).assertExists()
        compose.onNodeWithText("A white hare").assertDoesNotExist()
        compose.onNodeWithTag("meadow:transfer").performScrollTo().performClick()
        compose.onNodeWithText("Code for this meadow").assertDoesNotExist()
        compose.onNodeWithTag("meadow:code").performScrollTo().assertIsDisplayed()
    }

    @Test fun detailsFollowLocalTimeAndProgressAndAnimateBackToRest() {
        fun frame(details: MeadowDetails, phase: Float = 0f): Bitmap {
            val image = Bitmap.createBitmap(360, 164, Bitmap.Config.ARGB_8888)
            CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr,
                Canvas(android.graphics.Canvas(image)), Size(360f, 164f)) {
                drawMeadowFrame(MeadowSeason.SPRING, 1f, 56f, phase, details)
            }
            return image
        }
        val ordinary = frame(MeadowDetails.Still)
        for ((sessions, hour) in listOf(50 to 6, 50 to 19, 56 to 12, 57 to 12)) {
            val details = MeadowDetails.forVisit(sessions, hour)
            val still = frame(details)
            assertFalse("count=$sessions hour=$hour", ordinary.sameAs(still))
            assertTrue(still.sameAs(frame(details, 1f)))
            assertFalse(still.sameAs(frame(details, .42f)))
        }
        assertEquals(MeadowDetails.Still, MeadowDetails.forVisit(50, 12))
        assertEquals(listOf(5, 22, 39, 56), (0..65).filter { MeadowDetails.forVisit(it, 9).hare })
        assertEquals((5..9).toList(), (0..23).filter { MeadowDetails.forVisit(7, it).morning })
        assertEquals((17..20).toList(), (0..23).filter { MeadowDetails.forVisit(7, it).dusk })
    }
}
