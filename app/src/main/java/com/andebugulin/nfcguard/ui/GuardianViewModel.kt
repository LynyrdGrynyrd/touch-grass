package com.andebugulin.nfcguard.ui

import androidx.core.content.edit

import com.andebugulin.nfcguard.ActivationResult
import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.BlockMode
import com.andebugulin.nfcguard.data.AppLogger
import com.andebugulin.nfcguard.data.AppStateRepository
import com.andebugulin.nfcguard.data.ConfigManager
import com.andebugulin.nfcguard.data.StatsRepository
import com.andebugulin.nfcguard.StatsLog
import com.andebugulin.nfcguard.Mode
import com.andebugulin.nfcguard.ModeActivationLogic
import com.andebugulin.nfcguard.NfcTag
import com.andebugulin.nfcguard.NfcToggleLogic
import com.andebugulin.nfcguard.NfcScanGate
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.NfcUnlockLogic
import com.andebugulin.nfcguard.PendingUnlock
import com.andebugulin.nfcguard.PuckEligibility
import com.andebugulin.nfcguard.PuckSetupLogic
import com.andebugulin.nfcguard.FocusRitual
import com.andebugulin.nfcguard.Schedule
import com.andebugulin.nfcguard.ScheduleClock
import com.andebugulin.nfcguard.SchedulePlan
import com.andebugulin.nfcguard.service.BlockerService
import com.andebugulin.nfcguard.sync.StateSyncer
import com.andebugulin.nfcguard.TimeSlot
import com.andebugulin.nfcguard.ui.schedules.SchedulesScreen
import com.andebugulin.nfcguard.data.Permissions
import com.andebugulin.nfcguard.ui.puck.TapFeedback
import com.andebugulin.nfcguard.ui.puck.expectedRules

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.andebugulin.nfcguard.ui.nfc.ScanInbox
import com.andebugulin.nfcguard.ui.nfc.StickerSwap
import com.andebugulin.nfcguard.StickerReplacement
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class GuardianViewModel(application: Application) : AndroidViewModel(application) {

    private val context: Application = application
    private val repo: AppStateRepository = AppStateRepository.getInstance(application)

    val appState: StateFlow<AppState> = repo.state

    private val stats: StatsRepository = StatsRepository.getInstance(application)

    /** On-device usage stats for the stats screen. Not part of [AppState]. */
    val statsLog: StateFlow<StatsLog> = stats.log

    /** Safe Regime — stored separately from AppState to prevent bypass via config import */
    private val _safeRegimeEnabled = MutableStateFlow(true)
    val safeRegimeEnabled: StateFlow<Boolean> = _safeRegimeEnabled

    /** Anti-bypass challenge wait time, in seconds. Floor is 90s (raise-only) so
     *  it can be made harder but never weakened. Stored separately from AppState. */
    private val _challengeDurationSeconds = MutableStateFlow(CHALLENGE_DEFAULT_SECONDS)
    val challengeDurationSeconds: StateFlow<Int> = _challengeDurationSeconds

    /** Pending NFC unlock awaiting user duration choice */
    private val _pendingUnlock = MutableStateFlow<PendingUnlock?>(null)
    val pendingUnlock: StateFlow<PendingUnlock?> = _pendingUnlock

    init {
        // Safe Regime is intentionally outside AppState (so config import
        // can't disable the safety challenge). Direct prefs access.
        val prefs = context.getSharedPreferences("guardian_prefs", Context.MODE_PRIVATE)
        _safeRegimeEnabled.value = prefs.getBoolean("safe_regime_enabled", true)
        _challengeDurationSeconds.value =
            prefs.getInt("safe_regime_challenge_seconds", CHALLENGE_DEFAULT_SECONDS)
                .coerceAtLeast(CHALLENGE_MIN_SECONDS)

        StateSyncer.restartIfMissing(context)
    }

    fun setSafeRegimeEnabled(enabled: Boolean) {
        _safeRegimeEnabled.value = enabled
        val prefs = context.getSharedPreferences("guardian_prefs", Context.MODE_PRIVATE)
        prefs.edit { putBoolean("safe_regime_enabled", enabled) }
    }

    /** Set the anti-bypass challenge wait time. Coerced to the [CHALLENGE_MIN_SECONDS]
     *  floor so the challenge can be lengthened but never shortened past it. */
    fun setChallengeDurationSeconds(seconds: Int) {
        val coerced = seconds.coerceAtLeast(CHALLENGE_MIN_SECONDS)
        _challengeDurationSeconds.value = coerced
        val prefs = context.getSharedPreferences("guardian_prefs", Context.MODE_PRIVATE)
        prefs.edit { putInt("safe_regime_challenge_seconds", coerced) }
    }

    private suspend fun mutateConfig(transform: (AppState) -> AppState): Boolean {
        val accepted = repo.updateWith { previous ->
            val candidate = transform(previous)
            if (PuckEligibility.acceptsChange(previous, candidate)) candidate to true
            else previous to false
        }
        if (!accepted) android.widget.Toast.makeText(
            context, R.string.tg_config_rejected, android.widget.Toast.LENGTH_LONG
        ).show()
        return accepted
    }

    /** Recheck the empty configuration and access before committing both mode and timer. */
    internal fun startFirstTimer(app: String, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            val id = java.util.UUID.randomUUID().toString()
            val started = repo.updateWith { state ->
                if (!Permissions.allEssentialGranted(context) ||
                    !com.andebugulin.nfcguard.ui.puck.canTryTimer(context, app)
                ) return@updateWith state to false
                val next = com.andebugulin.nfcguard.FirstTimer.start(
                    state, id, context.getString(R.string.first_timer_name), app, System.currentTimeMillis()
                )
                if (next != null) next to true else state to false
            }
            onResult(started)
        }
    }

    internal fun addRitual(draft: FocusRitual, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            val modeId = java.util.UUID.randomUUID().toString()
            val scheduleId = java.util.UUID.randomUUID().toString()
            val saved = repo.updateWith { state ->
                val next = draft.addTo(state, modeId, scheduleId, System.currentTimeMillis())
                if (next != null && context.packageName !in draft.apps &&
                    PuckEligibility.acceptsChange(state, next)) next to true else state to false
            }
            onResult(saved)
        }
    }

    fun addMode(
        name: String,
        blockedApps: List<String>,
        blockMode: BlockMode = BlockMode.BLOCK_SELECTED,
        nfcTagIds: List<String> = emptyList(),
        tagUnlockLimits: Map<String, Long?> = emptyMap(),
        tapToToggle: Boolean = false,
        intention: String = "",
        gentle: Boolean = false
    ) {
        viewModelScope.launch {
            val newMode = Mode(
                id = java.util.UUID.randomUUID().toString(),
                name = name,
                blockedApps = blockedApps,
                blockMode = blockMode,
                nfcTagIds = nfcTagIds,
                tagUnlockLimits = tagUnlockLimits,
                tapToToggle = tapToToggle,
                intention = Mode.intentionDraft(intention).trim(),
                gentle = gentle && blockMode == BlockMode.BLOCK_SELECTED
            )
            mutateConfig { it.copy(modes = it.modes + newMode) }
        }
    }

    fun updateMode(
        id: String,
        name: String,
        blockedApps: List<String>,
        blockMode: BlockMode,
        nfcTagIds: List<String>,
        tagUnlockLimits: Map<String, Long?> = emptyMap(),
        tapToToggle: Boolean = false,
        intention: String? = null,
        gentle: Boolean? = null
    ) {
        viewModelScope.launch {
            mutateConfig { state ->
                // An NFC tap or schedule may have activated the mode after the editor opened.
                if (id in state.activeModes || id in state.timedModeReactivations) return@mutateConfig state
                state.copy(
                    modes = state.modes.map { mode ->
                        if (mode.id == id) mode.copy(
                            name = name,
                            blockedApps = blockedApps,
                            blockMode = blockMode,
                            nfcTagIds = nfcTagIds,
                            tagUnlockLimits = tagUnlockLimits,
                            tapToToggle = tapToToggle,
                            intention = intention?.let { Mode.intentionDraft(it).trim() } ?: mode.intention,
                            gentle = (gentle ?: mode.gentle) && blockMode == BlockMode.BLOCK_SELECTED
                        ) else mode
                    }
                )
            }
        }
    }

    fun deleteMode(id: String) {
        viewModelScope.launch {
            repo.update { state ->
                state.copy(
                    modes = state.modes.filter { it.id != id },
                    activeModes = state.activeModes - id,
                    schedules = state.schedules.map { schedule ->
                        schedule.copy(linkedModeIds = schedule.linkedModeIds.filter { it != id })
                    },
                    manuallyActivatedModes = state.manuallyActivatedModes - id,
                    timedModeDeactivations = state.timedModeDeactivations - id,
                    timedModeReactivations = state.timedModeReactivations - id,
                    pausedModeRemainingMs = state.pausedModeRemainingMs - id
                )
            }
            // Per-mode alarms are diffed from state by StateSyncer — no manual
            // schedule/cancel calls needed.
        }
    }

    /** @param forMillis how long it stays on, or null for no timer. */
    fun activateMode(modeId: String, forMillis: Long? = null): ActivationResult {
        val result = ModeActivationLogic.applyModeActivation(repo.current, modeId, timedUntilMillis = null)
        return when (result) {
            is ModeActivationLogic.ActivateModeResult.ModeNotFound -> ActivationResult.MODE_NOT_FOUND
            is ModeActivationLogic.ActivateModeResult.Conflict -> {
                val mode = repo.current.modes.find { it.id == modeId }
                AppLogger.log("MODE", "CONFLICT: Cannot activate '${result.modeName}' (${mode?.blockMode}) - conflicts with active modes")
                ActivationResult.BLOCK_MODE_CONFLICT
            }
            is ModeActivationLogic.ActivateModeResult.Activated -> {
                val mode = repo.current.modes.find { it.id == modeId }
                AppLogger.log("MODE", "Activating: '${mode?.name}' (${mode?.blockMode}, ${mode?.blockedApps?.size} apps, linked tags=${mode?.nfcTagIds?.size}, timed=${forMillis != null})")
                viewModelScope.launch {
                    repo.updateAt { current, clock ->
                        val latest = ModeActivationLogic.applyModeActivation(current, modeId, forMillis?.let { clock.wall + it })
                        (if (latest is ModeActivationLogic.ActivateModeResult.Activated) latest.newState else current) to Unit
                    }
                }
                ActivationResult.SUCCESS
            }
        }
    }

    fun deactivateMode(modeId: String) {
        val modeName = repo.current.modes.find { it.id == modeId }?.name ?: "unknown"
        AppLogger.log("MODE", "Deactivating: '$modeName' (id=$modeId)")
        viewModelScope.launch {
            repo.update { ModeActivationLogic.applyModeDeactivation(it, modeId).newState }
        }
    }

    fun markScheduleDeactivated(scheduleId: String) {
        viewModelScope.launch {
            repo.update { it.copy(deactivatedSchedules = it.deactivatedSchedules + scheduleId) }
        }
    }

    fun clearScheduleDeactivation(scheduleId: String) {
        viewModelScope.launch {
            repo.update { it.copy(deactivatedSchedules = it.deactivatedSchedules - scheduleId) }
        }
    }

    fun addSchedule(name: String, timeSlot: TimeSlot, linkedModeIds: List<String>, hasEndTime: Boolean) {
        viewModelScope.launch {
            val newSchedule = Schedule(
                id = java.util.UUID.randomUUID().toString(),
                name = name,
                timeSlot = timeSlot,
                linkedModeIds = linkedModeIds,
                hasEndTime = hasEndTime
            )
            mutateConfig { SchedulePlan.withSchedules(it, it.schedules + newSchedule, System.currentTimeMillis()) }
        }
    }

    fun updateSchedule(id: String, name: String, timeSlot: TimeSlot, linkedModeIds: List<String>, hasEndTime: Boolean) {
        viewModelScope.launch {
            mutateConfig { state ->
                val schedules = state.schedules.map { schedule ->
                    if (schedule.id == id) schedule.copy(
                        name = name,
                        timeSlot = timeSlot,
                        linkedModeIds = linkedModeIds,
                        hasEndTime = hasEndTime
                    ) else schedule
                }
                SchedulePlan.withSchedules(state, schedules, System.currentTimeMillis())
            }
        }
    }

    internal fun changeNextStart(
        reviewed: AppState, schedule: Schedule, start: Long, skip: Boolean,
        passedChallenge: Boolean, onResult: (Boolean) -> Unit
    ) {
        viewModelScope.launch {
            val saved = repo.updateWith { current ->
                val protectedStart = schedule.id in current.activeSchedules ||
                    schedule.linkedModeIds.any { it in current.activeModes || it in current.timedModeReactivations }
                val stale = current.activeModes != reviewed.activeModes ||
                    current.activeSchedules != reviewed.activeSchedules ||
                    current.modes != reviewed.modes || current.skippedScheduleStarts != reviewed.skippedScheduleStarts
                if (stale || (protectedStart && _safeRegimeEnabled.value && !passedChallenge))
                    return@updateWith current to false
                val next = SchedulePlan.changeNextStart(current, schedule, start, skip, System.currentTimeMillis())
                (next ?: current) to (next != null)
            }
            onResult(saved)
        }
    }

    fun deleteSchedule(id: String) {
        viewModelScope.launch {
            repo.update { it.copy(schedules = it.schedules.filter { s -> s.id != id },
                skippedScheduleStarts = it.skippedScheduleStarts - id) }
        }
    }

    // FIX #3: Returns false if tag already registered
    fun addNfcTag(tagId: String, name: String): Boolean {
        if (repo.current.nfcTags.any { it.id == tagId }) {
            return false
        }
        viewModelScope.launch {
            val newTag = NfcTag(id = tagId, name = name)
            repo.update { it.copy(nfcTags = it.nfcTags + newTag) }
        }
        return true
    }

    fun updateNfcTag(tagId: String, name: String) {
        viewModelScope.launch {
            repo.update { state ->
                state.copy(
                    nfcTags = state.nfcTags.map { tag ->
                        if (tag.id == tagId) tag.copy(name = name) else tag
                    }
                )
            }
        }
    }

    /**
     * Link [tagId] so that tapping it unlocks [modeIds], and only [modeIds].
     *
     * `Mode.nfcTagIds` is the single source of truth for this relationship —
     * the mode editor writes it from one side and the tag screen from the
     * other, so this walks every mode and adds or removes the tag to match.
     *
     * A newly linked tag gets no `tagUnlockLimits` entry, i.e. permanent
     * unlock. That is deliberate: it is the permissive default, and it keeps
     * `ModeEditorScreen`'s "no permanent unlock way" guard satisfiable rather
     * than tripping it behind the user's back.
     */
    fun setModesForTag(tagId: String, modeIds: Set<String>) {
        viewModelScope.launch {
            mutateConfig { state ->
                state.copy(
                    modes = state.modes.map { mode ->
                        val shouldLink = mode.id in modeIds
                        val isLinked = mode.nfcTagIds.contains(tagId)
                        when {
                            shouldLink && !isLinked ->
                                mode.copy(nfcTagIds = mode.nfcTagIds + tagId)
                            !shouldLink && isLinked ->
                                mode.copy(
                                    nfcTagIds = mode.nfcTagIds.filter { it != tagId },
                                    tagUnlockLimits = mode.tagUnlockLimits - tagId
                                )
                            else -> mode
                        }
                    }
                )
            }
        }
    }

    /**
     * Add [tagIds] to every mode the schedule switches on.
     *
     * A schedule has no tag relationship of its own — it activates modes, and
     * modes are what tags unlock. This is the shortcut that spares the user
     * opening each linked mode in turn; it only ever adds, so a tag already
     * linked to one of the modes is left alone along with its unlock limit.
     */
    fun linkTagsToScheduleModes(scheduleId: String, tagIds: Set<String>) {
        if (tagIds.isEmpty()) return
        viewModelScope.launch {
            mutateConfig { state ->
                val modeIds = state.schedules
                    .find { it.id == scheduleId }?.linkedModeIds.orEmpty().toSet()
                state.copy(
                    modes = state.modes.map { mode ->
                        if (mode.id in modeIds) {
                            mode.copy(nfcTagIds = (mode.nfcTagIds + tagIds).distinct())
                        } else {
                            mode
                        }
                    }
                )
            }
        }
    }

    private val _replacement = MutableStateFlow<StickerSwap?>(null)
    internal val replacement = _replacement.asStateFlow()

    internal fun beginReplacement(id: String) {
        if (_replacement.value?.step == StickerSwap.Step.SAVING) return
        scans.discard()
        taps.dismiss()
        _replacement.value = StickerReplacement.review(repo.current, id)?.let(::StickerSwap)
    }

    internal fun closeReplacement(): Boolean {
        if (_replacement.value?.step == StickerSwap.Step.SAVING) return false
        val received = _replacement.value?.receivedScan == true
        _replacement.value = null
        // A held verification sticker must not start or end focus on leaving.
        if (scans.discard() != null || received) practice.ignoreRead(android.os.SystemClock.elapsedRealtime())
        return true
    }

    internal fun saveReplacement(swap: StickerSwap) {
        if (swap !== _replacement.value || !swap.startSaving()) return
        viewModelScope.launch {
            val saved = repo.updateWith { current ->
                val next = swap.update(current)
                if (next == null) current to false else next to true
            }
            if (saved) _pendingUnlock.value = null
            swap.finish(saved)
        }
    }

    private fun AppState.withoutTag(tagId: String) = copy(
        nfcTags = nfcTags.filter { it.id != tagId },
        modes = modes.map { mode ->
            if (tagId in mode.effectiveNfcTagIds) mode.copy(
                nfcTagId = null,
                nfcTagIds = mode.effectiveNfcTagIds.filter { it != tagId },
                tagUnlockLimits = mode.tagUnlockLimits - tagId,
                tapToToggle = false
            ) else mode
        }
    )

    fun deleteNfcTag(tagId: String) {
        viewModelScope.launch { repo.update { it.withoutTag(tagId) } }
    }

    /** Only apply the reviewed choice, even if a schedule changed during the challenge. */
    internal fun recoverAccess(reviewed: AppState, lost: Set<String>, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            val applied = repo.updateWith { current ->
                if (current.activeModes != reviewed.activeModes ||
                    current.puckStartedAt != reviewed.puckStartedAt ||
                    current.nfcTags != reviewed.nfcTags) return@updateWith current to false
                val stopped = current.activeModes.fold(current) { state, id ->
                    ModeActivationLogic.applyModeDeactivation(state, id).newState
                }
                lost.fold(stopped) { state, id -> state.withoutTag(id) } to true
            }
            if (applied && reviewed.activeModes.isNotEmpty()) stats.recordRecovery()
            onResult(applied)
        }
    }

    internal val taps = TapFeedback(
        viewModelScope, appState, BlockerService.enforcement, BlockerService.idle,
        hasAccess = { Permissions.allEssentialGranted(context) },
        now = android.os.SystemClock::elapsedRealtime, stats = { statsLog.value },
        noticeDuration = context::noticeDurationMillis,
        completed = stats::recordPuckCompletion
    )

    internal val scans = ScanInbox()
    internal val practice = com.andebugulin.nfcguard.ui.nfc.TapPractice()
    private val scanGate = NfcScanGate()

    fun createPuckMode(apps: List<String>, tagId: String, focusName: String, tagName: String, onResult: (String?) -> Unit) {
        viewModelScope.launch {
            val id = java.util.UUID.randomUUID().toString()
            val result = repo.updateWith { state ->
                val created = PuckSetupLogic.create(state, id, apps.filterNot { it == context.packageName },
                    tagId, focusName, tagName)
                if (created == null) state to null else {
                    // A registration scan must not also toggle the newly created mode.
                    scanGate.accept(tagId, android.os.SystemClock.elapsedRealtime())
                    created.state to created.modeId
                }
            }
            onResult(result)
        }
    }

    fun handleNfcTag(
        tagId: String,
        receivedAt: Long = android.os.SystemClock.elapsedRealtime(),
        onWrongTag: () -> Unit = {}
    ) {
        if (tagId.isBlank()) return taps.unreadable()
        viewModelScope.launch {
            AppLogger.log("NFC", "Handling a tag for ${repo.current.activeModes.size} active modes")
            var changedMode: Mode? = null
            var previousStart: Long? = null
            var previouslyEnforced = false
            val toggle = repo.updateWith { state ->
                val decision = NfcToggleLogic.apply(state, tagId)
                if (decision.outcome != NfcToggleLogic.Outcome.USE_STOCK_UNLOCK &&
                    !scanGate.accept(tagId, receivedAt)
                ) return@updateWith state to null
                if (decision.outcome == NfcToggleLogic.Outcome.BLOCKED ||
                    decision.outcome == NfcToggleLogic.Outcome.UNBLOCKED) {
                    changedMode = state.modes.single { it.tapToToggle && tagId in it.effectiveNfcTagIds }
                    previousStart = state.puckStartedAt[changedMode?.id]
                    previouslyEnforced = decision.outcome == NfcToggleLogic.Outcome.UNBLOCKED &&
                        !BlockerService.idle.value && BlockerService.enforcement.value == state.expectedRules() &&
                        Permissions.allEssentialGranted(context)
                }
                decision.state to decision.outcome
            }
            if (toggle == null) return@launch
            if (toggle != NfcToggleLogic.Outcome.USE_STOCK_UNLOCK) {
                if (toggle != NfcToggleLogic.Outcome.UNAVAILABLE) _pendingUnlock.value = null
                val mode = changedMode
                if (mode == null) taps.unavailable()
                else {
                    if (toggle == NfcToggleLogic.Outcome.UNBLOCKED) stats.recordNfcUnlock()
                    taps.toggled(mode, toggle == NfcToggleLogic.Outcome.BLOCKED, previouslyEnforced, previousStart, receivedAt)
                }
                return@launch
            }
            taps.dismiss()
            val moment = ScheduleClock.momentOf(System.currentTimeMillis())

            val state = repo.current
            val pending = NfcUnlockLogic.computePendingUnlock(
                state = state,
                tagId = tagId,
                currentDayOfWeek = moment.day,
                currentMinuteOfDay = moment.minuteOfDay
            )
            if (pending == null) {
                // A different puck may validly start a second mode. Only report a
                // mismatch once both toggle and ordinary unlock have declined it.
                taps.unmatched(state.nfcTags.firstOrNull { it.id == tagId }?.name, state.activeModes.isNotEmpty())
                if (state.activeModes.isNotEmpty()) onWrongTag()
                return@launch
            }

            AppLogger.log("NFC", "Pending unlock: modes=${pending.modeIds.size}, schedules=${pending.schedulesToDeactivate.size}, limit=${pending.maxLimitMinutes}")
            _pendingUnlock.value = pending
        }
    }

    /** User confirmed unlock duration from dialog. null = permanent, otherwise how long until it is back on.
     *  selectedModeIds = which modes to actually unlock (subset of pending.modeIds). null = all. */
    fun confirmUnlock(forMillis: Long? = null, selectedModeIds: Set<String>? = null) {
        val pending = _pendingUnlock.value ?: return
        _pendingUnlock.value = null

        viewModelScope.launch {
            val result = repo.updateAt { currentState, clock ->
                val now = clock.wall
                val moment = ScheduleClock.momentOf(now, java.util.TimeZone.getTimeZone(clock.zone))
                val decision = NfcUnlockLogic.applyUnlock(
                    state = currentState,
                    pending = pending,
                    selectedModeIds = selectedModeIds,
                    reactivateAtMillis = forMillis?.let { now + it },
                    now = now,
                    currentDayOfWeek = moment.day,
                    currentMinuteOfDay = moment.minuteOfDay
                )
                decision.newState to decision
            }
            if (result.unlockedModeIds.isNotEmpty()) stats.recordNfcUnlock()
            // Per-mode alarms (cancel deactivations for the unlocked modes,
            // schedule reactivations if temporary) are diffed by StateSyncer.
        }
    }


    /** User dismissed the unlock dialog — do nothing, modes stay active */
    fun dismissUnlock() {
        _pendingUnlock.value = null
    }

    internal data class ResumeConflict(val modeId: String, val deadline: Long)
    private val _resumeConflict = MutableStateFlow<ResumeConflict?>(null)
    internal val resumeConflict = _resumeConflict.asStateFlow()

    internal fun dismissResumeConflict() {
        _resumeConflict.value = null
    }

    /** A failed early request leaves the original break and its remaining focus time intact.
     * At the actual deadline the normal expiry rules still clear an incompatible resume. */
    fun reactivateMode(modeId: String) {
        viewModelScope.launch {
            _resumeConflict.value = repo.updateWith { current ->
                val now = System.currentTimeMillis()
                val deadline = current.timedModeReactivations[modeId]
                val result = NfcUnlockLogic.applyReactivation(current, modeId, now)
                if (deadline != null && deadline > now && result is NfcUnlockLogic.ReactivationResult.Conflict) {
                    current to ResumeConflict(modeId, deadline)
                } else result.newState to null
            }
        }
    }

    fun importConfig(
        data: ConfigManager.ExportData,
        mergeMode: Boolean = false,
        reviewed: AppState? = null,
        onResult: (Boolean) -> Unit = {}
    ) {
        viewModelScope.launch {
            if (!ConfigManager.validStructure(data)) {
                onResult(false)
                return@launch
            }
            val accepted = repo.updateWith { state ->
                // Protect the entire reviewed pairing and session snapshot, including
                // paused modes and any sticker changed while the picker was open.
                if (reviewed != null && state != reviewed) {
                    return@updateWith state to false
                }
                // ConfigManager has already normalized data.modes (legacy
                // nfcTagId consolidated into nfcTagIds), so no per-mode
                // normalization needed here.
                val afterImport = if (mergeMode) {
                    val importModeMap = data.modes.associateBy { it.id }
                    val importScheduleMap = data.schedules.associateBy { it.id }
                    val importTagMap = data.nfcTags.associateBy { it.id }
                    val existingModeIds = state.modes.map { it.id }.toSet()
                    val existingScheduleIds = state.schedules.map { it.id }.toSet()
                    val existingTagIds = state.nfcTags.map { it.id }.toSet()

                    // For existing items: fully replace with imported version.
                    // For new items: append.
                    val mergedModes = state.modes.map { existing -> importModeMap[existing.id] ?: existing } +
                        data.modes.filter { it.id !in existingModeIds }
                    val mergedSchedules = state.schedules.map { existing -> importScheduleMap[existing.id] ?: existing } +
                        data.schedules.filter { it.id !in existingScheduleIds }
                    val mergedTags = state.nfcTags.map { existing -> importTagMap[existing.id] ?: existing } +
                        data.nfcTags.filter { it.id !in existingTagIds }

                    SchedulePlan.withSchedules(state.copy(modes = mergedModes, nfcTags = mergedTags),
                        mergedSchedules, System.currentTimeMillis(), importing = true)
                } else {
                    // Replace: overwrite all config, reset runtime state.
                    AppState(modes = data.modes, schedules = data.schedules, nfcTags = data.nfcTags)
                }

                // Clean up orphaned tag references after import (a mode might
                // reference a tag id that no longer exists in nfcTags).
                val validTagIds = afterImport.nfcTags.map { it.id }.toSet()
                val localModes = state.modes.associateBy { it.id }
                val candidate = afterImport.copy(
                    modes = afterImport.modes.map { mode ->
                        val cleaned = mode.nfcTagIds.filter { it in validTagIds || it == "ANY" }
                        val cleanedLimits = mode.tagUnlockLimits.filterKeys { it in validTagIds || it == "ANY" }
                        // Keep the note on its original device when restoring the same mode.
                        val local = localModes[mode.id]?.takeIf { it.name == mode.name }
                        // Removing every explicit sticker would quietly grant any sticker access.
                        if (mode.nfcTagIds.isNotEmpty() && cleaned.isEmpty()) return@updateWith state to false
                        mode.copy(nfcTagIds = cleaned, tagUnlockLimits = cleanedLimits,
                            intention = local?.intention.orEmpty())
                    }
                )
                if (ConfigManager.validLinks(candidate) && PuckEligibility.acceptsChange(state, candidate)) {
                    candidate to true
                } else state to false
            }
            if (accepted) _pendingUnlock.value = null
            onResult(accepted)
        }
    }

    /** Activate a schedule manually from the SchedulesScreen.
     *  This activates the schedule's linked modes and marks the schedule as active,
     *  so the end-alarm will properly deactivate everything. */
    fun activateScheduleManually(scheduleId: String): ActivationResult {
        val result = ModeActivationLogic.applyManualScheduleActivation(repo.current, scheduleId, System.currentTimeMillis())
        return when (result) {
            is ModeActivationLogic.ManualScheduleActivationResult.ScheduleNotFound ->
                ActivationResult.MODE_NOT_FOUND
            is ModeActivationLogic.ManualScheduleActivationResult.Conflict ->
                ActivationResult.BLOCK_MODE_CONFLICT
            is ModeActivationLogic.ManualScheduleActivationResult.Activated -> {
                val schedule = repo.current.schedules.find { it.id == scheduleId }
                AppLogger.log("SCHEDULE", "Manually activating schedule '${schedule?.name}' with ${schedule?.linkedModeIds?.size} modes")
                viewModelScope.launch {
                    repo.update { current ->
                        val latest = ModeActivationLogic.applyManualScheduleActivation(current, scheduleId, System.currentTimeMillis())
                        if (latest is ModeActivationLogic.ManualScheduleActivationResult.Activated) latest.newState else current
                    }
                }
                ActivationResult.SUCCESS
            }
        }
    }

    companion object {
        /**
         * Floor for the anti-bypass challenge, in seconds.
         *
         * Separate from [CHALLENGE_DEFAULT_SECONDS]: the default is what a new
         * install gets, the floor is how far a user may wind it down. They were
         * one constant, which meant lowering the floor would also have lowered
         * what everybody starts on.
         */
        const val CHALLENGE_MIN_SECONDS = 60

        /** What a fresh install starts with. */
        const val CHALLENGE_DEFAULT_SECONDS = 90
    }

}
