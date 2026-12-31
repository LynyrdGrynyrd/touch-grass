package com.andebugulin.nfcguard.service

import android.content.Context
import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.BlockDecider
import com.andebugulin.nfcguard.BlockMode
import com.andebugulin.nfcguard.PuckEligibility
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.ScheduleClock
import com.andebugulin.nfcguard.data.InstalledApps
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.TimeZone

/** A mode can have a known end without the app becoming available at that time. */
internal data class BlockReason(
    val packageName: String,
    val allowList: Boolean,
    val causes: List<Cause>,
    val intentions: List<String> = emptyList(),
    val gentle: Boolean = false
) {
    data class Cause(
        val name: String,
        val endsAt: Long? = null,
        val scheduled: Boolean = false,
        val puck: String? = null
    )
}

/**
 * Explain a real service decision. While Android is delivering a service command,
 * the configuration and the service can briefly disagree. Use generic copy then.
 */
internal fun blockReason(
    state: AppState,
    packageName: String,
    now: Long = System.currentTimeMillis(),
    enforcement: BlockerService.Enforcement? = null,
    zone: TimeZone = TimeZone.getDefault()
): BlockReason? {
    val rule = BlockDecider.ruleFor(state)
    if (enforcement != null && (state.activeModes != enforcement.modes || rule != enforcement.rule)) return null
    // Only called for packages the service already checked against the system launcher.
    if (BlockDecider.decide(packageName, false, state.activeModes, rule.apps, rule.blockMode) !=
        BlockDecider.Decision.BLOCK) return null

    val moment = ScheduleClock.momentOf(now, zone)
    val allowList = rule.blockMode == BlockMode.ALLOW_SELECTED
    val matching = state.modes.filter { mode ->
        mode.id in state.activeModes && mode.blockMode == rule.blockMode &&
            (allowList || packageName in mode.blockedApps)
    }
    val causes = matching.map { mode ->
        // BlockDecider combines allow lists by union. A denial means all such lists
        // exclude this app, whereas only matching block lists contribute to a block.

        val timer = state.timedModeDeactivations[mode.id]
        if (timer != null) return@map BlockReason.Cause(mode.name, endsAt = timer)

        val puck = if (mode.tapToToggle && PuckEligibility.issue(state, mode) == null) {
            state.nfcTags.find { it.id == mode.effectiveNfcTagIds.single() }?.name
        } else null
        if (puck != null) return@map BlockReason.Cause(mode.name, puck = puck)

        // ScheduleTransitions ends an untimed mode at the first linked end alarm.
        // A matching time window alone does not prove a schedule actually started.
        val end = state.schedules.mapNotNull scheduleEnd@{ schedule ->
            if (schedule.id !in state.activeSchedules || schedule.id in state.deactivatedSchedules ||
                !schedule.hasEndTime || mode.id !in schedule.linkedModeIds) return@scheduleEnd null
            ScheduleClock.heldEnd(state, schedule.id)?.let { return@scheduleEnd it }
            val occurrence = ScheduleClock.occurrenceAt(schedule, moment.day, moment.minuteOfDay)
                ?: return@scheduleEnd null
            ScheduleClock.nextTrigger(occurrence.slot, end = true, nowMillis = now, timeZone = zone)
        }.minOrNull()
        BlockReason.Cause(mode.name, endsAt = end, scheduled = end != null)
    }
    if (causes.isEmpty()) return null
    return BlockReason(
        packageName, allowList, causes,
        intentions = matching.map { it.intention.trim() }.filter { it.isNotEmpty() }.distinct(),
        gentle = !allowList && matching.all { it.gentle }
    )
}

/** @param site the blocked website on screen. It names the block when its app is not installed. */
internal fun BlockReason.title(context: Context, site: String? = null): String {
    val name = InstalledApps.label(context, packageName).takeIf { it != packageName && it.isNotBlank() } ?: site
    return if (name == null) context.getString(R.string.tg_block_title)
    else context.getString(R.string.block_app_title, name)
}

internal fun BlockReason.details(context: Context, now: Long = System.currentTimeMillis()): String {
    val zone = java.time.ZoneId.systemDefault()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val locale = context.resources.configuration.locales[0]
    return causes.joinToString("\n") { cause ->
        val deadline = cause.endsAt
        when {
            cause.puck != null -> context.getString(R.string.block_puck, cause.name, cause.puck)
            deadline == null -> context.getString(R.string.block_untimed, cause.name)
            deadline <= now -> context.getString(R.string.block_still_active, cause.name)
            else -> {
                val end = Instant.ofEpochMilli(deadline).atZone(zone)
                val pattern = if (end.toLocalDate() == today) "HH:mm" else "MMM d, HH:mm"
                val time = end.format(DateTimeFormatter.ofPattern(pattern, locale))
                context.getString(if (cause.scheduled) R.string.block_schedule else R.string.block_timer,
                    cause.name, time)
            }
        }
    }
}

internal fun BlockReason.hint(): Int = when {
    gentle -> R.string.gentle_visit_stay
    allowList -> R.string.block_not_allowed
    causes.size > 1 -> R.string.block_multiple
    causes.single().puck != null -> R.string.block_keep_going
    else -> R.string.tg_block_instructions
}
