package com.andebugulin.nfcguard.service

/**
 * Strategy for stopping the user from using a blocked app.
 *
 * Two implementations: [OverlayEnforcer] (full-screen `BLOCKED` view via
 * SYSTEM_ALERT_WINDOW) and [ForceCloseEnforcer] (send HOME, kill bg
 * processes). The service picks which to invoke per check:
 * overlay when accessibility is off, force-close when on (because the
 * overlay races with accessibility's own window events on MIUI/Samsung).
 *
 * Both enforcers' [onAllowed] hooks run on every check that finds nothing
 * to block. Either may have leftover state from an earlier check.
 */
interface Enforcer {

    /** True when the overlay was presented or Android accepted the HOME action. */
    suspend fun block(packageName: String): Boolean

    /** No blocked app is in view. Clean up so the next block starts fresh. */
    suspend fun onAllowed()

    /** Tear down anything held (views, listeners). Called from `onDestroy`. */
    fun onDestroy()
}
