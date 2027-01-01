package com.andebugulin.nfcguard.data

import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.ClockAnchor
import com.andebugulin.nfcguard.ClockGuard
import com.andebugulin.nfcguard.ClockReading
import com.andebugulin.nfcguard.Mode
import com.andebugulin.nfcguard.ScheduleTransitions
import com.andebugulin.nfcguard.sync.StateSyncer

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Single owner of the persisted `AppState`.
 *
 * One process-wide instance backed by `guardian_prefs:app_state`.
 * All writers go through [update] / [updateWith]; readers observe
 * [state] (or read [current] for a snapshot).
 */
class AppStateRepository private constructor(private val appContext: Context) {

    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val storage = RecoverablePreference(prefs, APP_STATE_KEY)
    internal val needsRecovery = storage.needsRecovery

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val writeMutex = Mutex()

    /** The clock the stored times belong to. Kept out of [AppState], so it is never exported. */
    private var clock = readClock()

    private val _state = MutableStateFlow(readAndMigrateFromPrefs())
    val state: StateFlow<AppState> = _state.asStateFlow()

    /** Read-only snapshot of the current state. */
    val current: AppState get() = _state.value

    /**
     * Atomic read-modify-write: apply [transform] to the latest state and
     * persist the result. Returns the new state. Concurrent calls are
     * serialized through a mutex.
     *
     * If [transform] returns a value equal to the current state, nothing
     * is written (silent no-op).
     */
    suspend fun update(transform: (AppState) -> AppState): AppState = writeMutex.withLock {
        follow()
        persist(transform(current))
    }

    /**
     * Bring stored times onto the phone's current clock. Every update does this
     * first. Anything else that compares a stored time with the clock must too:
     * an alarm fires early when the clock is moved past it.
     */
    suspend fun followClock() = writeMutex.withLock { follow() }

    /** @return the reading that the stored times now belong to. */
    private fun follow(): ClockReading {
        val now = DeviceClock.read(appContext)
        val saved = clock
        // The clock may have been changed between the start of this boot and now.
        val atBoot = if (saved == null || saved.boot == now.boot) null
            else DeviceClock.firstReading(appContext, now.boot)
        val (state, anchor) = if (atBoot == null) current to saved else ClockGuard.follow(current, saved, atBoot)
        val (moved, next) = ClockGuard.follow(state, anchor, now)
        clock = next
        if (moved != current) {
            AppLogger.log("CLOCK", "The clock changed. Focus keeps the real time it had left")
            save(moved)
        } else if (saved == null || !next.isSameClock(saved)) {
            prefs.edit { putClock() }
        }
        return now
    }

    // All activation paths (including the widget) use the same clock. Store no
    // history after a mode stops and never invent a start for a legacy session.
    private fun persist(candidate: AppState): AppState {
        val previous = current
        if (candidate == previous) return previous

        val starts = buildMap {
            for (mode in candidate.modes) {
                if (!mode.tapToToggle || mode.id !in candidate.activeModes) continue
                val start = if (mode.id !in previous.activeModes) System.currentTimeMillis()
                    else previous.puckStartedAt[mode.id] ?: continue
                put(mode.id, start)
            }
        }
        // A held end lasts only while its schedule still has something to stop.
        val held = candidate.heldScheduleEnds.filterKeys { id ->
            candidate.schedules.any { it.id == id && ScheduleTransitions.canEnd(candidate, it) }
        }
        val next = candidate.copy(puckStartedAt = starts, heldScheduleEnds = held)
        save(next)
        return next
    }

    private fun save(next: AppState) {
        val previous = current
        storage.write(json.encodeToString(next)) { putClock() }
        _state.value = next
        StateSyncer.sync(appContext, oldState = previous, newState = next)
    }

    private fun SharedPreferences.Editor.putClock() {
        putString(CLOCK_KEY, json.encodeToString(clock))
    }

    private fun readClock(): ClockAnchor? = try {
        prefs.getString(CLOCK_KEY, null)?.let { json.decodeFromString<ClockAnchor>(it) }
    } catch (e: SerializationException) {
        AppLogger.log("CLOCK", "Starting from the current clock (${e.javaClass.simpleName})")
        null
    }

    /**
     * Variant of [update] that also returns a caller-supplied value
     * alongside the new state — useful when the transform produces a
     * result object (e.g. a sealed `ScheduleActivationResult`) that
     * the caller needs for post-write logging or side effects.
     *
     * The transform returns `(newState, returnValue)`. Mutex semantics
     * and the no-op equality short-circuit are the same as [update].
     */
    suspend fun <R> updateWith(transform: (AppState) -> Pair<AppState, R>): R = updateAt { state, _ -> transform(state) }

    /**
     * Variant of [updateWith] for comparing stored times with the clock. The
     * clock can change at any moment, so [transform] gets the very reading that
     * the stored times were just brought onto.
     */
    suspend fun <R> updateAt(transform: (AppState, ClockReading) -> Pair<AppState, R>): R = writeMutex.withLock {
        val now = follow()
        val (next, returned) = transform(current, now)
        persist(next)
        returned
    }

    /**
     * Load the persisted state, then run a one-time migration that
     * normalizes any legacy `Mode.nfcTagId` (the deprecated single-tag
     * field) into the `nfcTagIds` list and persists the result.
     *
     * After this runs, all stored modes have `nfcTagId == null` — app
     * code can read `mode.nfcTagIds` directly without going through the
     * `effectiveNfcTagIds` fallback.
     *
     * The deprecated field stays in the data class so kotlinx.serialization
     * can still read pre-migration JSON. Removing it from the data class
     * would silently drop the value (with `ignoreUnknownKeys = true`),
     * regressing affected users to "any tag unlocks" behavior.
     */
    private fun readAndMigrateFromPrefs(): AppState {
        val decoded = storage.read { json.decodeFromString<AppState>(it) } ?: return AppState()

        @Suppress("DEPRECATION")
        val legacyCount = decoded.modes.count { it.nfcTagId != null }
        if (legacyCount == 0) return decoded

        val migrated = decoded.copy(
            modes = decoded.modes.map { m ->
                if (m.effectiveNfcTagIds.isEmpty()) m
                else m.copy(nfcTagId = null, nfcTagIds = m.effectiveNfcTagIds)
            }
        )
        storage.write(json.encodeToString(migrated))
        AppLogger.log("REPO", "Migrated $legacyCount mode(s) from legacy nfcTagId field")
        return migrated
    }

    internal suspend fun replaceUnreadableOriginal(): Boolean = withContext(Dispatchers.IO) {
        writeMutex.withLock { storage.replaceOriginal(json.encodeToString(current)) }
    }

    companion object {
        private const val PREFS_NAME = "guardian_prefs"
        private const val APP_STATE_KEY = "app_state"
        private const val CLOCK_KEY = "clock_anchor"

        @Volatile
        private var INSTANCE: AppStateRepository? = null

        fun getInstance(context: Context): AppStateRepository {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: AppStateRepository(context.applicationContext).also { INSTANCE = it }
            }
        }
    }
}
