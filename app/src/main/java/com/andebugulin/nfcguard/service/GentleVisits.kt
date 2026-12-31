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

    /**
     * The app that is open to a visit, given every app [inView]. The visit ends once its app is out of view.
     * Only Touch Grass may be in view while a deliberate app launch is in flight.
     */
    @Synchronized fun visiting(inView: Set<String>, inTouchGrass: Boolean): String? {
        waiting?.let {
            val stillHere = if (it.fromOverlay) it.app in inView else inTouchGrass
            if (!stillHere) waiting = null
        }
        val current = visit ?: return null
        if (remaining(current) > 0) {
            if (current.app in inView) {
                current.arrived = true
                return current.app
            }
            if (!current.arrived && inTouchGrass) return null
        }
        visit = null
        return null
    }

    /** The app being visited, for a moment when it is unclear which apps are in view. */
    @Synchronized fun current(): String? = visit?.takeIf { it.arrived && remaining(it) > 0 }?.app

    /** Milliseconds until the visit in progress runs out. */
    @Synchronized fun remainingVisit(): Long? = visit?.let(::remaining)?.takeIf { it > 0 }

    private fun remaining(visit: Visit): Long {
        val limit = if (visit.arrived) visit.length.minutes * 60_000L else LAUNCH_MS
        return limit - (now() - visit.started)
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
