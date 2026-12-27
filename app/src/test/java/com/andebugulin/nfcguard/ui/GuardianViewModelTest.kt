package com.andebugulin.nfcguard.ui

import com.andebugulin.nfcguard.ActivationResult
import com.andebugulin.nfcguard.BlockMode
import com.andebugulin.nfcguard.DayTime
import com.andebugulin.nfcguard.FocusRitual
import com.andebugulin.nfcguard.RitualWindow
import com.andebugulin.nfcguard.TimeSlot
import com.andebugulin.nfcguard.data.AppStateRepository
import com.andebugulin.nfcguard.data.ConfigManager
import com.andebugulin.nfcguard.testing.grantOverlayPermission
import com.andebugulin.nfcguard.testing.mode
import com.andebugulin.nfcguard.testing.resetAppStateRepository
import com.andebugulin.nfcguard.testing.schedule
import com.andebugulin.nfcguard.testing.tag

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The ViewModel is a thin orchestrator over the repository, so these tests
 * target the parts that are not just delegation: the safe-regime settings that
 * deliberately live outside AppState, and the import paths with their
 * orphan-cleanup pass.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class GuardianViewModelTest {

    /** A hung test should name itself rather than stall the whole task. */
    @get:Rule val timeout: Timeout = Timeout.seconds(15)

    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var vm: GuardianViewModel

    private fun prefs() = app.getSharedPreferences("guardian_prefs", Context.MODE_PRIVATE)

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        resetAppStateRepository()
        grantOverlayPermission()
        prefs().edit().clear().commit()
        vm = GuardianViewModel(app)
    }

    @After fun tearDown() {
        runCatching {
            val clear = androidx.lifecycle.ViewModel::class.java.getDeclaredMethod("clear")
            clear.isAccessible = true
            clear.invoke(vm)
        }
        Dispatchers.resetMain()
    }

    // ─── modes ────────────────────────────────────────────────────────────

    @Test fun `recovery leaves every tag and mode untouched when another mode starts during the wait`() {
        vm.importConfig(ConfigManager.ExportData(2,
            listOf(mode("m1", tagIds = listOf("a")), mode("m2")), emptyList(), listOf(tag("a", "Desk"))))
        vm.activateMode("m1")
        val preview = vm.appState.value
        vm.activateMode("m2")
        var applied: Boolean? = null
        vm.recoverAccess(preview, setOf("a")) { applied = it }
        assertEquals(false, applied)
        assertEquals(setOf("m1", "m2"), vm.appState.value.activeModes)
        assertEquals("Desk", vm.appState.value.nfcTags.single().name)
    }

    @Test fun `recovery stops requests and only forgets the reviewed tag`() {
        vm.importConfig(ConfigManager.ExportData(2,
            listOf(mode("m1", tagIds = listOf("a")).copy(tapToToggle = true),
                mode("m2", tagIds = listOf("b"))), emptyList(), listOf(tag("a", "Desk"), tag("b", "Bag"))))
        vm.activateMode("m1")
        vm.activateMode("m2")
        val preview = vm.appState.value
        val completions = vm.statsLog.value.completedPuckSessions
        var applied: Boolean? = null
        vm.recoverAccess(preview, setOf("a")) { applied = it }
        assertEquals(true, applied)
        val after = vm.appState.value
        assertTrue(after.activeModes.isEmpty())
        assertEquals("Bag", after.nfcTags.single().name)
        assertEquals(listOf("b"), after.modes.single { it.id == "m2" }.effectiveNfcTagIds)
        assertFalse(after.modes.single { it.id == "m1" }.tapToToggle)
        assertEquals(completions, vm.statsLog.value.completedPuckSessions)
    }

    @Test fun `the meadow count survives daily stats changes and older logs default to zero`() {
        val log = kotlinx.serialization.json.Json.decodeFromString<com.andebugulin.nfcguard.StatsLog>("""{"days":{}}""")
        assertEquals(0, log.completedPuckSessions)
        val stats = com.andebugulin.nfcguard.data.StatsRepository.getInstance(app)
        val before = stats.log.value.completedPuckSessions
        stats.recordPuckCompletion()
        stats.recordNfcUnlock()
        stats.recordRecovery()
        assertEquals(before + 1, stats.log.value.completedPuckSessions)
        val raw = app.getSharedPreferences("guardian_stats", Context.MODE_PRIVATE).getString("stats_log", null)!!
        assertEquals(stats.log.value,
            kotlinx.serialization.json.Json.decodeFromString<com.andebugulin.nfcguard.StatsLog>(raw))
    }

    @Test fun `saving a ritual persists both choices once and keeps the reminder out of backups`() {
        val draft = FocusRitual("Study", "Read the private letter", listOf("example.news"),
            RitualWindow(setOf(2, 4), 15 * 60, 16 * 60))
        val results = mutableListOf<Boolean>()
        vm.addRitual(draft.copy(apps = listOf(app.packageName))) { results.add(it) }
        assertTrue(vm.appState.value.modes.isEmpty())
        assertTrue(vm.appState.value.schedules.isEmpty())

        repeat(2) { vm.addRitual(draft) { results.add(it) } }

        assertEquals(listOf(false, true, false), results)
        val saved = vm.appState.value
        val mode = saved.modes.single()
        assertEquals(draft.intention, mode.intention)
        assertEquals(listOf(mode.id), saved.schedules.single().linkedModeIds)
        assertTrue(saved.activeModes.isEmpty())
        assertTrue(saved.activeSchedules.isEmpty())
        assertFalse(ConfigManager.exportToJson(saved).contains(draft.intention))
        assertFalse(ConfigManager.exportToYaml(saved).contains(draft.intention))
    }

    @Test fun `addMode persists a mode`() {
        vm.addMode("Focus", listOf("com.a"))

        val m = AppStateRepository.getInstance(app).current.modes.single()
        assertEquals("Focus", m.name)
        assertEquals(listOf("com.a"), m.blockedApps)
    }

    @Test fun `deleteMode removes it and clears it from active state`() {
        vm.addMode("Focus", listOf("com.a"))
        val id = AppStateRepository.getInstance(app).current.modes.single().id

        vm.activateMode(id)
        vm.deleteMode(id)

        val state = AppStateRepository.getInstance(app).current
        assertEquals(0, state.modes.size)
        assertFalse(state.activeModes.contains(id))
    }

    @Test fun `activating two conflicting block modes is rejected`() {
        vm.addMode("Blocklist", listOf("com.a"), BlockMode.BLOCK_SELECTED)
        vm.addMode("Allowlist", listOf("com.b"), BlockMode.ALLOW_SELECTED)
        val modes = AppStateRepository.getInstance(app).current.modes

        assertEquals(ActivationResult.SUCCESS, vm.activateMode(modes[0].id))
        assertEquals(ActivationResult.BLOCK_MODE_CONFLICT, vm.activateMode(modes[1].id))
    }

    @Test fun `activating an unknown mode reports MODE_NOT_FOUND`() {
        assertEquals(ActivationResult.MODE_NOT_FOUND, vm.activateMode("ghost"))
    }

    // ─── safe regime lives outside AppState ───────────────────────────────

    @Test fun `safe regime defaults to enabled`() {
        assertTrue(vm.safeRegimeEnabled.value)
    }

    @Test fun `safe regime is stored in prefs, not AppState`() {
        vm.setSafeRegimeEnabled(false)

        assertFalse(vm.safeRegimeEnabled.value)
        assertFalse(prefs().getBoolean("safe_regime_enabled", true))
    }

    @Test fun `challenge duration cannot be lowered below the floor`() {
        vm.setChallengeDurationSeconds(10)
        assertEquals(GuardianViewModel.CHALLENGE_MIN_SECONDS, vm.challengeDurationSeconds.value)
    }

    /**
     * The floor and the starting value are separate on purpose: a fresh
     * install begins at the longer default, and the floor is only how far it
     * may be wound down.
     */
    @Test fun `a fresh install starts above the floor`() {
        assertEquals(GuardianViewModel.CHALLENGE_DEFAULT_SECONDS, vm.challengeDurationSeconds.value)
        assertTrue(
            "the default must not sit on the floor",
            GuardianViewModel.CHALLENGE_DEFAULT_SECONDS > GuardianViewModel.CHALLENGE_MIN_SECONDS
        )
    }

    @Test fun `challenge duration can be raised`() {
        vm.setChallengeDurationSeconds(300)
        assertEquals(300, vm.challengeDurationSeconds.value)
    }

    @Test fun `an imported config cannot disable the safety challenge`() {
        vm.setSafeRegimeEnabled(true)

        vm.importConfig(ConfigManager.ExportData(1, emptyList(), emptyList(), emptyList()))

        assertTrue("import must never weaken the safety gate", vm.safeRegimeEnabled.value)
    }

    // ─── import ───────────────────────────────────────────────────────────

    @Test fun `replace import overwrites config and resets runtime state`() {
        vm.addMode("Old", listOf("com.old"))
        val oldId = AppStateRepository.getInstance(app).current.modes.single().id
        vm.activateMode(oldId)
        vm.handleNfcTag("old-tag")
        assertNotNull(vm.pendingUnlock.value)
        kotlinx.coroutines.runBlocking {
            AppStateRepository.getInstance(app).update {
                it.copy(scheduleLastStartedAt = mapOf("old-schedule" to 123L))
            }
        }

        vm.importConfig(ConfigManager.ExportData(
            1, listOf(mode(id = "new", name = "New")), emptyList(), emptyList()
        ), mergeMode = false)

        val state = AppStateRepository.getInstance(app).current
        assertEquals(listOf("new"), state.modes.map { it.id })
        assertTrue("runtime state must reset on replace", state.activeModes.isEmpty())
        assertTrue(state.scheduleLastStartedAt.isEmpty())
        assertNull(vm.pendingUnlock.value)
    }

    @Test fun `merge import replaces matching ids and appends new ones`() {
        vm.importConfig(ConfigManager.ExportData(
            1, listOf(mode(id = "m1", name = "Original")), emptyList(), emptyList()
        ), mergeMode = false)

        vm.importConfig(ConfigManager.ExportData(
            1, listOf(mode(id = "m1", name = "Replaced"), mode(id = "m2", name = "Added")),
            emptyList(), emptyList()
        ), mergeMode = true)

        val modes = AppStateRepository.getInstance(app).current.modes
        assertEquals(2, modes.size)
        assertEquals("Replaced", modes.single { it.id == "m1" }.name)
        assertEquals("Added", modes.single { it.id == "m2" }.name)
    }

    @Test fun `import drops tag references that no longer exist`() {
        vm.importConfig(ConfigManager.ExportData(
            version = 1,
            modes = listOf(mode(id = "m1", tagIds = listOf("ghost-tag", "real-tag"))),
            schedules = emptyList(),
            nfcTags = listOf(tag(id = "real-tag"))
        ), mergeMode = false)

        val m = AppStateRepository.getInstance(app).current.modes.single()
        assertEquals("orphan tag reference must be cleaned up", listOf("real-tag"), m.nfcTagIds)
    }

    @Test fun `an import cannot turn a specific sticker into any sticker by removing all references`() {
        val existing = vm.appState.value
        for (merge in listOf(true, false)) {
            var accepted: Boolean? = null
            vm.importConfig(ConfigManager.ExportData(
                modes = listOf(mode("m1", tagIds = listOf("missing"))),
                schedules = emptyList(), nfcTags = emptyList()
            ), mergeMode = merge) { accepted = it }
            assertEquals(false, accepted)
            assertEquals(existing, vm.appState.value)
        }
    }

    // ─── schedules and tags ───────────────────────────────────────────────

    @Test fun `addSchedule persists it`() {
        vm.addSchedule("Work", TimeSlot(listOf(DayTime(1, 9, 0, 17, 0))), listOf("m1"), true)

        assertEquals("Work", AppStateRepository.getInstance(app).current.schedules.single().name)
    }

    @Test fun `addNfcTag rejects a duplicate id`() {
        assertTrue(vm.addNfcTag("tag-1", "Desk"))
        assertFalse("same tag must not register twice", vm.addNfcTag("tag-1", "Desk again"))
    }

    @Test fun `deleteNfcTag removes it`() {
        vm.addNfcTag("tag-1", "Desk")
        vm.deleteNfcTag("tag-1")

        assertEquals(0, AppStateRepository.getInstance(app).current.nfcTags.size)
    }

    // ─── NFC unlock ───────────────────────────────────────────────────────

    @Test fun `an incompatible early resume keeps the break and its original remaining time`() {
        vm.importConfig(ConfigManager.ExportData(2, listOf(
            mode("work", tagIds = listOf("t1")), mode("study", blockMode = BlockMode.ALLOW_SELECTED)
        ), emptyList(), listOf(tag("t1"))))
        vm.activateMode("work", System.currentTimeMillis() + 3_600_000L)
        vm.handleNfcTag("t1")
        val deadline = System.currentTimeMillis() + 300_000L
        vm.confirmUnlock(deadline)
        val remaining = vm.appState.value.pausedModeRemainingMs.getValue("work")
        assertEquals(ActivationResult.SUCCESS, vm.activateMode("study"))
        val before = vm.appState.value
        vm.reactivateMode("work")
        assertEquals(before, vm.appState.value)
        assertEquals(GuardianViewModel.ResumeConflict("work", deadline), vm.resumeConflict.value)
        vm.dismissResumeConflict()
        vm.deactivateMode("study")
        val now = System.currentTimeMillis()
        vm.reactivateMode("work")
        val resumed = vm.appState.value
        assertNull(vm.resumeConflict.value)
        assertEquals(setOf("work"), resumed.activeModes)
        assertTrue(resumed.timedModeDeactivations.getValue("work") in
            (now + remaining)..(System.currentTimeMillis() + remaining))
        assertTrue(resumed.timedModeReactivations.isEmpty())
    }

    @Test fun `scanning an unknown tag raises no pending unlock`() {
        vm.handleNfcTag("unknown-tag")
        assertNull(vm.pendingUnlock.value)
    }

    @Test fun `a second paired puck starts its mode without a wrong tag warning`() {
        val modes = listOf("a", "b").map {
            mode(id = it, apps = listOf("com.example.$it"), tagIds = listOf(it)).copy(tapToToggle = true)
        }
        vm.importConfig(ConfigManager.ExportData(2, modes, emptyList(), listOf(tag(id = "a"), tag(id = "b"))))
        var warnings = 0
        vm.handleNfcTag("a") { warnings++ }
        vm.handleNfcTag("b") { warnings++ }
        assertEquals(setOf("a", "b"), vm.appState.value.activeModes)
        assertEquals(0, warnings)

        vm.handleNfcTag("unknown") { warnings++ }
        assertEquals(1, warnings)
        assertNull(vm.pendingUnlock.value)
    }

    @Test fun `scanning a linked tag on an active mode raises a pending unlock`() {
        vm.importConfig(ConfigManager.ExportData(
            1, listOf(mode(id = "m1", tagIds = listOf("t1"))), emptyList(), listOf(tag(id = "t1"))
        ), mergeMode = false)
        vm.activateMode("m1")

        vm.handleNfcTag("t1")

        assertNotNull(vm.pendingUnlock.value)
        assertTrue(vm.pendingUnlock.value!!.modeIds.contains("m1"))
    }

    @Test fun `confirming an unlock deactivates the mode and clears the pending state`() {
        vm.importConfig(ConfigManager.ExportData(
            1, listOf(mode(id = "m1", tagIds = listOf("t1"))), emptyList(), listOf(tag(id = "t1"))
        ), mergeMode = false)
        vm.activateMode("m1")
        vm.handleNfcTag("t1")

        vm.confirmUnlock()

        assertNull(vm.pendingUnlock.value)
        assertFalse(AppStateRepository.getInstance(app).current.activeModes.contains("m1"))
    }

    @Test fun `saving a note keeps one line and a whole code point at the length limit`() {
        val note = "A\n" + "a".repeat(117) + "🌱"
        vm.addMode("Study", listOf("com.a"), gentle = true, intention = note + "extra")
        val saved = vm.appState.value.modes.single()
        assertEquals("A " + "a".repeat(117) + "🌱", saved.intention)
        assertTrue(saved.gentle)
        vm.updateMode(saved.id, saved.name, saved.blockedApps, BlockMode.ALLOW_SELECTED, emptyList(), gentle = true)
        val changed = vm.appState.value.modes.single()
        assertFalse(changed.gentle)
        assertEquals(saved.intention, changed.intention)
    }

    @Test fun `restoring on this phone only keeps reminders for matching modes`() {
        vm.addMode("Focus", listOf("com.a"), intention = "Read a page")
        val local = vm.appState.value.modes.single()
        val backup = ConfigManager.ExportData(2, listOf(local.copy(intention = "External")), emptyList(), emptyList())
        for (merge in listOf(true, false)) {
            vm.importConfig(backup, mergeMode = merge)
            assertEquals("Read a page", vm.appState.value.modes.single().intention)
        }
        vm.importConfig(backup.copy(modes = listOf(local.copy(name = "Different"))))
        assertEquals("", vm.appState.value.modes.single().intention)
    }

    @Test fun `a late editor save cannot make a running mode gentle`() {
        vm.addMode("Work", listOf("com.a"))
        val local = vm.appState.value.modes.single()
        vm.activateMode(local.id)
        vm.updateMode(local.id, local.name, local.blockedApps, local.blockMode, emptyList(), gentle = true)
        assertFalse(vm.appState.value.modes.single().gentle)
    }
}
