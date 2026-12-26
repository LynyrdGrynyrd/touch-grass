package com.andebugulin.nfcguard.ui

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.andebugulin.nfcguard.DayTime
import com.andebugulin.nfcguard.TimeSlot
import com.andebugulin.nfcguard.data.ConfigManager
import com.andebugulin.nfcguard.testing.cancelViewModel
import com.andebugulin.nfcguard.testing.grantOverlayPermission
import com.andebugulin.nfcguard.testing.mode
import com.andebugulin.nfcguard.testing.resetAppStateRepository
import com.andebugulin.nfcguard.testing.schedule
import com.andebugulin.nfcguard.testing.tag
import com.andebugulin.nfcguard.ui.schedules.ScheduleCard
import com.andebugulin.nfcguard.ui.schedules.ScheduleState
import com.andebugulin.nfcguard.ui.schedules.SchedulesScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertTrue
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
class SchedulesScreenTest {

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

    private fun show() = compose.setContent {
        MinimalistTheme { SchedulesScreen(viewModel = vm, onBack = {}) }
    }

    @Test fun `late alarm warning opens Android settings for this app`() {
        org.robolectric.shadows.ShadowAlarmManager.setCanScheduleExactAlarms(false)
        show()
        compose.onNodeWithText("Open alarm settings").assertIsDisplayed().performClick()
        val intent = org.robolectric.Shadows.shadowOf(app).nextStartedActivity
        org.junit.Assert.assertEquals(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, intent.action)
        org.junit.Assert.assertEquals("package:${app.packageName}", intent.dataString)
    }

    @Test fun `renders the schedules header`() {
        show()
        compose.onNodeWithText("SCHEDULES").assertIsDisplayed()
    }

    @Test fun `tells the user to create modes first when none exist`() {
        show()
        // A schedule is meaningless without a mode to link, so the screen
        // steers the user to modes rather than offering an unusable form.
        compose.onNodeWithText("Create a mode").assertIsDisplayed()
    }

    @Test fun `offers schedule creation once a mode exists`() {
        vm.importConfig(ConfigManager.ExportData(
            1, listOf(mode(id = "m1", name = "Focus")), emptyList(), emptyList()
        ))
        show()
        compose.onAllNodesWithText("New schedule", substring = true).onFirst().assertIsDisplayed()
    }

    @Test fun `lists an existing schedule by name`() {
        vm.importConfig(ConfigManager.ExportData(
            1,
            listOf(mode(id = "m1", name = "Focus")),
            listOf(schedule(id = "s1", name = "Work Hours", modeIds = listOf("m1"))),
            emptyList()
        ))
        show()
        compose.onAllNodesWithText("Work Hours", substring = true).onFirst().assertIsDisplayed()
    }

    @Test fun `renders several schedules`() {
        vm.importConfig(ConfigManager.ExportData(
            1,
            listOf(mode(id = "m1", name = "Focus")),
            listOf(
                schedule(id = "s1", name = "Work Hours", modeIds = listOf("m1")),
                schedule(id = "s2", name = "Sleep Time", modeIds = listOf("m1"), day = 2)
            ),
            emptyList()
        ))
        show()
        compose.onAllNodesWithText("Work Hours", substring = true).onFirst().assertIsDisplayed()
        compose.onAllNodesWithText("Sleep Time", substring = true).onFirst().assertIsDisplayed()
    }

    @Test fun `a puck alone offers a route to create a separate scheduled mode`() {
        vm.importConfig(ConfigManager.ExportData(1,
            listOf(mode(tagIds = listOf("t1")).copy(tapToToggle = true)), emptyList(), listOf(tag())))
        var opened = false
        compose.setContent {
            MinimalistTheme { SchedulesScreen(viewModel = vm, onBack = {}, onModes = { opened = true }) }
        }
        compose.onNodeWithText("Go to modes").performClick()
        assertTrue(opened)
    }

    @Test fun `a shared weekday range shows overnight and the actual linked mode`() {
        val weekday = schedule().copy(timeSlot = TimeSlot((1..5).map { DayTime(it, 22, 0, 7, 0) }))
        compose.setContent {
            MinimalistTheme {
                ScheduleCard(weekday, listOf(mode(name = "Wind down")), ScheduleState.NONE, false,
                    onActivate = {}, onEdit = {}, onDelete = {})
            }
        }
        compose.onNodeWithText("Weekdays").assertIsDisplayed()
        compose.onNodeWithText("22:00 – 07:00 next day").assertIsDisplayed()
        compose.onNodeWithText("Wind down").assertIsDisplayed()
        compose.onNodeWithTag(TestTags.Schedules.linkTags(weekday.id)).assertDoesNotExist()
    }

    @Test fun `dedicated puck tags stay out of the schedule tag picker`() {
        val puckMode = mode(id = "m2", name = "Desk", tagIds = listOf("t1")).copy(tapToToggle = true)
        vm.importConfig(ConfigManager.ExportData(1, listOf(mode(), puckMode), listOf(schedule()), listOf(tag())))
        show()
        compose.onNodeWithTag(TestTags.Schedules.linkTags("s1")).performClick()
        compose.onNodeWithTag(TestTags.Schedules.tagOption("t1")).assertDoesNotExist()
        compose.onNodeWithTag(TestTags.Schedules.TAGS_SAVE).assertIsNotEnabled()
    }

    @Test @Config(qualifiers = "w320dp-h500dp")
    fun `a start-only schedule explains the missing end and keeps actions reachable`() {
        vm.importConfig(ConfigManager.ExportData(1, listOf(mode()), listOf(schedule(hasEndTime = false)), emptyList()))
        show()
        compose.onNodeWithText("No automatic end").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(TestTags.Schedules.delete("s1")).performScrollTo().performClick()
        compose.onNodeWithText("DELETE SCHEDULE?").assertIsDisplayed()
    }

    @Test fun `review a skipped start in the week then undo it before it runs`() {
        vm.importConfig(ConfigManager.ExportData(1, listOf(mode()), listOf(schedule()), emptyList()))
        show()
        fun tap(tag: String) = compose.onNodeWithTag(tag).performScrollTo().performClick()
        tap("schedule:next:s1")
        compose.onNodeWithTag("schedule:confirmStart").performClick()
        compose.onNodeWithText("Restore start").performScrollTo().assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(vm.appState.value.skippedScheduleStarts["s1"].orEmpty().size == 1)
            assertTrue(vm.appState.value.activeModes.isEmpty())
        }
        tap("schedule:week")
        compose.onNodeWithText("Times follow your phone’s clock", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Start skipped", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        tap("schedule:next:s1")
        compose.onNodeWithTag("schedule:confirmStart").performClick()
        compose.onNodeWithText("Skip next start").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertTrue(vm.appState.value.skippedScheduleStarts.isEmpty()) }
    }

    @Test fun `a linked running mode requires a challenge and cancelling keeps the start`() {
        vm.importConfig(ConfigManager.ExportData(1, listOf(mode()), listOf(schedule()), emptyList()))
        vm.setSafeRegimeEnabled(true)
        vm.activateMode("m1")
        show()
        compose.onNodeWithTag("schedule:next:s1").performScrollTo().performClick()
        compose.onNodeWithTag("schedule:confirmStart").performClick()
        compose.onNodeWithText("Change a start linked to active or paused focus", substring = true).assertExists()
        compose.onNodeWithTag(TestTags.Challenge.GIVE_UP).assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertTrue(vm.appState.value.skippedScheduleStarts.isEmpty())
            assertTrue("m1" in vm.appState.value.activeModes)
        }
    }
}
