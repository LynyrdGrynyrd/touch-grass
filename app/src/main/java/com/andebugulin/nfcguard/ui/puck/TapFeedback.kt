package com.andebugulin.nfcguard.ui.puck

import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.BlockDecider
import com.andebugulin.nfcguard.Mode
import com.andebugulin.nfcguard.service.BlockerService.Enforcement
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal const val TAP_CONFIRMATION_TIMEOUT_MS = 3_500L

internal enum class TapStage {
    STARTING, ENDING, STARTED, ENDED, CANCELLED, NEEDS_ACCESS, UNCONFIRMED, UNAVAILABLE, UNREADABLE, WRONG_TAG, UNLINKED, UNLOCK_ONLY
}

internal data class TapNotice(
    val id: Long,
    val stage: TapStage,
    val name: String,
    val remaining: List<String> = emptyList(),
    val atMillis: Long = 0L,
    val appCount: Int = 0,
    val allowList: Boolean = false
)

internal fun AppState.expectedRules() = Enforcement(activeModes, BlockDecider.ruleFor(this))

// Receipt of an idle signal and retirement of the old rules are separate writes.
// A restart with the same block list must also retire the previous observation.
private class TapTarget(snapshot: AppState) {
    val expected = snapshot.expectedRules()
    private val starts = snapshot.puckStartedAt
    val empty = expected.modes.isEmpty()

    fun isCurrent(state: AppState) = state.puckStartedAt == starts && state.expectedRules() == expected

    fun matches(report: Enforcement?, idle: Boolean) =
        if (empty) idle && report == null else !idle && report == expected
}

/**
 * One short-lived observation per deliberate tap. A matching service report is
 * required even when an earlier session used the exact same list of apps.
 * Kept in the ViewModel so recreation can neither repeat a pulse nor count twice.
 */
internal class TapFeedback(
    private val scope: CoroutineScope,
    private val state: StateFlow<AppState>,
    private val enforcement: StateFlow<Enforcement?>,
    private val idle: StateFlow<Boolean>,
    private val hasAccess: () -> Boolean,
    private val now: () -> Long,
    private val stats: () -> com.andebugulin.nfcguard.StatsLog = { com.andebugulin.nfcguard.StatsLog() },
    private val wallTime: () -> Long = System::currentTimeMillis,
    private val noticeDuration: (Int, Boolean) -> Long = { base, _ -> base.toLong() },
    private val completed: () -> Unit
) {
    private val current = MutableStateFlow<TapNotice?>(null)
    val notice = current.asStateFlow()
    private val endCard = MutableStateFlow<SessionFinish?>(null)
    val finish = endCard.asStateFlow()
    fun closeFinish() { endCard.value = null }
    private val baselines = mutableMapOf<String, AttemptBaseline>()
    private var serial = 0L
    private var hiddenThrough = -1L
    private var stayThrough = 0L
    fun stayHere() { stayThrough = serial }
    private var lastPulse = 0L
    private val confirmedStarts = mutableMapOf<String, Long>()
    private var pulseTarget: TapTarget? = null
    private var observation: Job? = null
    private val history = TapResponses()
    val responses = history.values

    fun clearResponses() = history.clear()

    fun onBackground() {
        // A scan may still be queued or waiting for the repository. Retire its
        // presentation too, even if we resume before the service responds.
        hiddenThrough = now()
        dismiss()
    }

    fun dismiss() {
        // Only retire the presentation. Even if a different sticker is read,
        // finish accounting for a previously confirmed session as it stops.
        closeFinish()
        ++serial
        pulseTarget = null
        current.value = null
    }

    /** Permission settings can change in split screen without an onStop or a new service report. */
    fun recheckAccess(message: TapNotice) {
        if (message != current.value) return
        val obsolete = when (message.stage) {
            TapStage.NEEDS_ACCESS -> hasAccess()
            TapStage.STARTED, TapStage.ENDED -> pulseTarget?.empty == false && !hasAccess()
            else -> false
        }
        if (obsolete) dismiss()
    }

    fun unreadable() = explain(TapStage.UNREADABLE, "")

    fun unavailable() = explain(TapStage.UNAVAILABLE, "")

    fun unmatched(sticker: String?, active: Boolean) {
        if (active) {
            val snapshot = state.value
            val puck = snapshot.modes.singleOrNull { it.id in snapshot.activeModes && it.tapToToggle }
            val tag = puck?.effectiveNfcTagIds?.singleOrNull()
            explain(TapStage.WRONG_TAG, snapshot.nfcTags.find { it.id == tag }?.name.orEmpty())
        } else if (sticker != null) explain(TapStage.UNLOCK_ONLY, sticker)
        else explain(TapStage.UNLINKED, "")
    }

    private fun explain(stage: TapStage, name: String) {
        dismiss()
        val info = TapNotice(serial, stage, name, atMillis = now())
        current.value = info
        scope.launch {
            delay(noticeDuration(4_000, false))
            current.compareAndSet(info, null)
        }
    }

    fun toggled(
        mode: Mode,
        starting: Boolean,
        previouslyEnforced: Boolean,
        previousStart: Long? = null,
        receivedAt: Long = now()
    ) {
        dismiss()
        // Only a real toggle supersedes the previous request. Do this synchronously:
        // StateFlow can conflate rapid off/on changes before the observer runs.
        observation?.cancel()
        history.begin(starting, receivedAt, now())
        val snapshot = state.value
        if ((mode.id in snapshot.activeModes) != starting) {
            history.finish(TapOutcome.INTERRUPTED, now())
            return
        }
        val target = TapTarget(snapshot)
        val expected = target.expected
        val stillOn = snapshot.modes.filter { it.id != mode.id && it.id in expected.modes }.map { it.name }
        val id = serial
        fun canPresent() = id == serial && receivedAt > hiddenThrough
        val wasOn = previouslyEnforced || (previousStart != null && confirmedStarts[mode.id] == previousStart)
        val baseline = baselines.remove(mode.id)?.takeIf {
            previousStart != null && confirmedStarts[mode.id] == previousStart
        }
        baselines.keys.retainAll(snapshot.activeModes)
        val endedAt = wallTime()
        val minutes = previousStart?.takeIf { it in 1..endedAt }?.let { (endedAt - it) / 60_000L }
        confirmedStarts.keys.retainAll(snapshot.activeModes)
        confirmedStarts.remove(mode.id)
        fun show(stage: TapStage) {
            if (!canPresent()) return
            current.value = TapNotice(id, stage, mode.name, stillOn, now(),
                expected.rule.apps.size, expected.rule.blockMode == com.andebugulin.nfcguard.BlockMode.ALLOW_SELECTED)
        }
        observation = scope.launch {
            val check = launch {
                delay(180)
                show(if (starting) TapStage.STARTING else TapStage.ENDING)
            }
            val result = withTimeoutOrNull(TAP_CONFIRMATION_TIMEOUT_MS) {
                combine(state, enforcement, idle) { actual, report, stopped ->
                    when {
                        !target.isCurrent(actual) -> TapOutcome.INTERRUPTED
                        !target.empty && !hasAccess() -> TapOutcome.NEEDS_ACCESS
                        target.matches(report, stopped) -> TapOutcome.CONFIRMED
                        else -> null
                    }
                }.first { it != null }
            } ?: TapOutcome.TIMED_OUT
            check.cancel()
            // A combined emission can be stale by the time its collector resumes.
            if (result == TapOutcome.INTERRUPTED || !target.isCurrent(state.value) ||
                (result == TapOutcome.CONFIRMED && !target.matches(enforcement.value, idle.value))
            ) {
                history.finish(TapOutcome.INTERRUPTED, now())
                if (id == serial) current.value = null
                return@launch
            }
            // Ending a start that never took effect is a cancellation, not a completed session.
            val outcome = if (result == TapOutcome.CONFIRMED && !starting && !wasOn)
                TapOutcome.INTERRUPTED else result
            history.finish(outcome, now())
            val stage = when (outcome) {
                TapOutcome.TIMED_OUT -> TapStage.UNCONFIRMED
                TapOutcome.NEEDS_ACCESS -> TapStage.NEEDS_ACCESS
                TapOutcome.INTERRUPTED -> TapStage.CANCELLED
                TapOutcome.CONFIRMED -> if (starting) TapStage.STARTED else TapStage.ENDED
            }
            if (stage == TapStage.STARTED) {
                snapshot.puckStartedAt[mode.id]?.let {
                    confirmedStarts[mode.id] = it
                    baselines[mode.id] = AttemptBaseline(stats())
                }
            }
            if (stage == TapStage.ENDED) completed()
            if (!canPresent()) return@launch
            if (stage == TapStage.ENDED && target.empty) {
                val log = stats()
                endCard.value = SessionFinish(id, mode.name, minutes, baseline?.delta(log), log.completedPuckSessions)
            }
            if (outcome == TapOutcome.CONFIRMED) pulseTarget = target
            show(stage)
            // Withdraw a message early if the user changes the rules or the
            // service loses confirmation while the message is visible.
            val review = stage == TapStage.NEEDS_ACCESS
            val base = if (review || stage == TapStage.UNCONFIRMED) 5_000 else 2_800
            withTimeoutOrNull(noticeDuration(base, review)) {
                combine(state, enforcement, idle) { actual, report, stopped ->
                    !target.isCurrent(actual) || when (stage) {
                        TapStage.STARTED, TapStage.ENDED -> !target.matches(report, stopped)
                        TapStage.UNCONFIRMED -> target.matches(report, stopped)
                        else -> false
                    }
                }.first { it }
            }
            if (id == serial) {
                pulseTarget = null
                current.value = null
            }
        }
    }

    /** Recheck at dispatch. A revocation, second tap or interrupted service cancels the exit. */
    fun mayReturnHome(message: TapNotice): Boolean {
        val target = pulseTarget ?: return false
        // A requested extension takes priority over the optional automatic exit.
        if (noticeDuration(1_400, true) > 1_400L) return false
        return message == current.value && message.id > stayThrough && message.id == lastPulse && message.stage == TapStage.STARTED &&
            now() - message.atMillis in 1_200L..2_500L && target.isCurrent(state.value) &&
            target.matches(enforcement.value, idle.value) && hasAccess()
    }

    /** Called from the foreground only. Never replay an old cue after Android resumes the app. */
    fun takePulse(message: TapNotice, foreground: Boolean): Boolean {
        if (!foreground || message != current.value || message.id <= lastPulse ||
            message.stage !in setOf(TapStage.STARTED, TapStage.ENDED)) return false
        lastPulse = message.id
        val target = pulseTarget ?: return false
        return now() - message.atMillis in 0..900L && target.isCurrent(state.value) &&
            target.matches(enforcement.value, idle.value) && (target.empty || hasAccess())
    }
}
