package com.andebugulin.nfcguard.service

/**
 * One optional visit to one app. This is deliberately process-local. It never
 * changes the user's mode, removes packages from a rule or schedules an alarm.
 * UI actions run on Main, foreground observations on the monitor thread.
 */
internal class GentleVisits(private val now: () -> Long) {
    enum class Length(val minutes: Int) { ONE(1), TWO(2), FIVE(5) }
    class Pause(val app: String, val fromOverlay: Boolean, val started: Long, val length: Length)
    private class Visit(val app: String, val started: Long, val length: Length, var arrived: Boolean)
    private var waiting: Pause? = null
    private var visit: Visit? = null

    @Synchronized fun begin(app: String, fromOverlay: Boolean, length: Length = Length.FIVE): Pause =
        Pause(app, fromOverlay, now(), length).also { waiting = it }

    @Synchronized fun remaining(pause: Pause): Long? =
        if (waiting !== pause) null else (PAUSE_MS - (now() - pause.started)).coerceAtLeast(0)

    @Synchronized fun cancel(pause: Pause) {
        if (waiting === pause) waiting = null
    }

    @Synchronized fun enter(pause: Pause): Boolean {
        if (remaining(pause) != 0L) return false
        waiting = null
        visit = Visit(pause.app, now(), pause.length, arrived = pause.fromOverlay)
        return true
    }

    /** Only Touch Grass may be in front while a deliberate app launch is in flight. */
    @Synchronized fun allows(app: String, inTouchGrass: Boolean): Boolean {
        waiting?.let {
            val stillHere = if (it.fromOverlay) app == it.app else inTouchGrass
            if (!stillHere) waiting = null
        }
        val current = visit ?: return false
        val age = now() - current.started
        if (age in 0 until current.length.minutes * 60_000L && (current.arrived || age < LAUNCH_MS)) {
            if (app == current.app) {
                current.arrived = true
                return true
            }
            if (!current.arrived && inTouchGrass) return false
        }
        visit = null
        return false
    }

    @Synchronized fun reset() {
        waiting = null
        visit = null
    }

    companion object {
        const val PAUSE_MS = 10_000L
        private const val LAUNCH_MS = 3_000L
    }
}
