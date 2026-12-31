package com.andebugulin.nfcguard

/**
 * Pure block/allow decision for a foreground app.
 *
 * Extracted from BlockerService so the policy is unit-testable without
 * an emulator. The platform-dependent input — "is this package the
 * current system launcher?" — is computed by the caller (PackageManager
 * is needed) and passed in as a boolean.
 *
 * Decision precedence (top wins):
 *   1. Critical system app (settings, dialer, IMEs, our own package, …) → ALLOW
 *   2. The system launcher → ALLOW
 *   3. No active modes → ALLOW (nothing to block)
 *   4. BLOCK_SELECTED: in blocklist → BLOCK, else ALLOW
 *      ALLOW_SELECTED: in allowlist → ALLOW, else BLOCK
 */
object BlockDecider {

    enum class Decision { BLOCK, ALLOW }

    /**
     * Phone calls, call screens and emergency help under the names phone makers use.
     * The current default phone app is added at run time.
     */
    val CALL_APPS: Set<String> = setOf(
        "com.android.phone",
        "com.android.dialer",
        "com.google.android.dialer",
        "com.android.emergency",
        "com.android.server.telecom",
        "com.android.incallui",
        "com.samsung.android.dialer",
        "com.samsung.android.incallui",
        "com.samsung.android.emergency",
        "com.sec.android.emergencylauncher",
        "com.sec.android.app.safetyassurance",
        "com.google.android.apps.safetyhub",
        "com.android.sos",
        "com.oplus.sos",
        "com.oppo.sos",
        "com.huawei.sos"
    )

    /**
     * Apps that must never be blocked. The list is shared with the mode
     * editor UI so users can't accidentally pick a system package and
     * lock themselves out (e.g. blocking Settings would prevent them
     * from un-blocking Settings).
     */
    val CRITICAL_SYSTEM_APPS: Set<String> = CALL_APPS + setOf(
        "com.android.settings",
        "com.android.systemui",
        "com.google.android.gms",
        "com.google.android.gsf",
        "com.android.providers.settings",
        "com.android.keychain",
        "android",
        "com.android.packageinstaller",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.google.android.packageinstaller",
        "com.samsung.android.packageinstaller",
        "com.miui.packageinstaller",
        "com.miui.global.packageinstaller",
        // Android 14 moved the share sheet out of "android".
        "com.android.intentresolver",
        "com.android.contacts",
        "com.android.cellbroadcastreceiver",
        "com.android.cellbroadcastreceiver.module",
        "com.google.android.cellbroadcastreceiver",
        "com.android.inputmethod.latin",
        "com.google.android.inputmethod.latin",
        "com.samsung.android.honeyboard",
        "com.andebugulin.nfcguard",
        "org.touchgrass.nfcguard",
        // Lock screen / security apps
        "com.android.settings.lockscreen",
        "com.android.security",
        "com.miui.securitycenter",
        "com.samsung.android.lool",
        "com.coloros.lockscreen"
    )

    /**
     * What a set of active modes enforces together. Under BLOCK_SELECTED
     * [apps] are blocked; under ALLOW_SELECTED they are the only apps left
     * usable.
     */
    data class Rule(val blockMode: BlockMode, val apps: Set<String>)

    /**
     * Combine [activeModes] into one [Rule]. Any ALLOW_SELECTED mode wins:
     * only ALLOW modes contribute, and the union of their allowlists is what
     * stays usable. Otherwise the blocklists are unioned.
     */
    fun ruleFor(activeModes: List<Mode>): Rule {
        val allowModes = activeModes.filter { it.blockMode == BlockMode.ALLOW_SELECTED }
        return if (allowModes.isNotEmpty()) {
            Rule(BlockMode.ALLOW_SELECTED, allowModes.flatMap { it.blockedApps }.toSet())
        } else {
            Rule(BlockMode.BLOCK_SELECTED, activeModes.flatMap { it.blockedApps }.toSet())
        }
    }

    /** [ruleFor] the modes currently active in [state]. */
    fun ruleFor(state: AppState): Rule =
        ruleFor(state.modes.filter { it.id in state.activeModes })

    /** Whether [rule] blocks [app]. [exempt] holds the packages this phone relies on, such as its home screen. */
    fun blocks(rule: Rule, app: String, exempt: Set<String> = emptySet()): Boolean = when {
        app in CRITICAL_SYSTEM_APPS || app in exempt -> false
        rule.blockMode == BlockMode.BLOCK_SELECTED -> app in rule.apps
        else -> app !in rule.apps
    }

    fun decide(
        currentApp: String,
        isLauncher: Boolean,
        activeModeIds: Set<String>,
        blockedApps: Set<String>,
        blockMode: BlockMode
    ): Decision {
        if (isLauncher || activeModeIds.isEmpty()) return Decision.ALLOW
        return if (blocks(Rule(blockMode, blockedApps), currentApp)) Decision.BLOCK else Decision.ALLOW
    }
}
