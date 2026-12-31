package com.andebugulin.nfcguard.service

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.telecom.TelecomManager

/**
 * The home screens and other apps this phone relies on, whatever their package names.
 * Looking them up costs several calls into the system, so the answer is kept for [MAX_AGE_MS].
 */
internal class PhonePackages(private val context: Context) {
    data class Found(val launchers: Set<String>, val essential: Set<String>)

    private var found: Found? = null
    private var foundAt = 0L

    /** The person may have changed a default app while the screen was locked or Settings was open. */
    @Synchronized fun forget() {
        found = null
    }

    @Synchronized fun current(): Found {
        val now = SystemClock.elapsedRealtime()
        found?.takeIf { now - foundAt < MAX_AGE_MS }?.let { return it }
        foundAt = now
        return look().also { found = it }
    }

    private fun look(): Found {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val telecom = context.getSystemService(TelecomManager::class.java)
        val keyboard = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        return Found(
            launchers = context.packageManager.queryIntentActivities(home, 0)
                .mapTo(HashSet()) { it.activityInfo.packageName },
            essential = setOfNotNull(
                context.packageName,
                telecom?.defaultDialerPackage,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) telecom?.systemDialerPackage else null,
                keyboard?.let(ComponentName::unflattenFromString)?.packageName
            )
        )
    }

    private companion object {
        const val MAX_AGE_MS = 60_000L
    }
}
