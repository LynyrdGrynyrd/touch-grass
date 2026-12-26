package com.andebugulin.nfcguard.service

/**
 * One optional visit to one app. This is deliberately process-local. It never
 * changes the user's mode, removes packages from a rule or schedules an alarm.
 * UI actions run on Main, foreground observations on the monitor thread.
 */
internal class GentleVisits(private val now: () -> Long) {
    class Pause(val app: String, val fromOverlay: Boolean, val started: Long)
    private class Visit(val app: String, val started: Long, var arrived: Boolean)
    private var waiting: Pause? = null
    private var visit: Visit? = null

    @Synchronized fun begin(app: String, fromOverlay: Boolean): Pause =
        Pause(app, fromOverlay, now()).also { waiting = it }

    @Synchronized fun remaining(pause: Pause): Long? =
        if (waiting !== pause) null else (PAUSE_MS - (now() - pause.started)).coerceAtLeast(0)

    @Synchronized fun cancel(pause: Pause) {
        if (waiting === pause) waiting = null
    }

    @Synchronized fun enter(pause: Pause): Boolean {
        if (remaining(pause) != 0L) return false
        waiting = null
        visit = Visit(pause.app, now(), arrived = pause.fromOverlay)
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
        if (age in 0 until VISIT_MS && (current.arrived || age < LAUNCH_MS)) {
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
        const val VISIT_MS = 5 * 60_000L
        private const val LAUNCH_MS = 3_000L
    }
}
