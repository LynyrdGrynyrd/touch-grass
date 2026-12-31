package com.andebugulin.nfcguard.service

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.telecom.TelecomManager
import android.view.accessibility.AccessibilityManager
import com.andebugulin.nfcguard.SiteRules

/**
 * The home screens and other apps this phone relies on, whatever their package names.
 * Looking them up costs several calls into the system, so the answer is kept for [MAX_AGE_MS].
 */
internal class PhonePackages(private val context: Context) {
    data class Found(
        val launchers: Set<String>,
        /** Never blocked. Includes [dialers]. */
        val essential: Set<String>,
        val dialers: Set<String> = emptySet(),
        /**
         * Apps the person installed and can open, looked up only for an allow list. It covers their
         * floating windows, such as chat heads. Preinstalled apps are left out: their floating
         * windows can be an alarm, the assistant or a navigation control. So are accessibility tools.
         */
        val chosen: Set<String> = emptySet()
    )

    private var found: Found? = null
    private var foundAt = 0L

    /** The person may have changed a default app while the screen was locked or Settings was open. */
    @Synchronized fun forget() {
        found = null
    }

    @Synchronized fun current(allowList: Boolean): Found {
        val now = SystemClock.elapsedRealtime()
        found?.takeIf { now - foundAt < MAX_AGE_MS }?.let { return it }
        foundAt = now
        return look(allowList).also { found = it }
    }

    private fun look(allowList: Boolean): Found {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val telecom = context.getSystemService(TelecomManager::class.java)
        val dialers = setOfNotNull(
            telecom?.defaultDialerPackage,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) telecom?.systemDialerPackage else null
        )
        val keyboard = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        return Found(
            launchers = context.packageManager.queryIntentActivities(home, 0)
                .mapTo(HashSet()) { it.activityInfo.packageName },
            essential = dialers + setOfNotNull(
                context.packageName, keyboard?.let(ComponentName::unflattenFromString)?.packageName
            ),
            dialers = dialers,
            chosen = if (allowList) chosenApps() else emptySet()
        )
    }

    private fun chosenApps(): Set<String> {
        val open = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val tools = context.getSystemService(AccessibilityManager::class.java)
            .getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .mapNotNullTo(HashSet()) { it.resolveInfo?.serviceInfo?.packageName }
        return context.packageManager.queryIntentActivities(open, 0).map { it.activityInfo.applicationInfo }
            // Some phones come with Facebook or Messenger.
            .filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 || SiteRules.hasSite(it.packageName) }
            .mapTo(HashSet()) { it.packageName } - tools
    }

    private companion object {
        const val MAX_AGE_MS = 60_000L
    }
}
