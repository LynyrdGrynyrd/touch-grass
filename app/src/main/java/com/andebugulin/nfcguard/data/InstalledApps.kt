package com.andebugulin.nfcguard.data

import android.content.ActivityNotFoundException
import android.content.Context
import android.graphics.drawable.Drawable

/**
 * Name and icon of an installed app by package name, for showing users what
 * a mode blocks. An app uninstalled since it was picked falls back to its
 * package name and no icon rather than disappearing from the list.
 */
object InstalledApps {

    fun label(context: Context, packageName: String): String = runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
    }.getOrDefault(packageName)

    fun isInstalled(context: Context, packageName: String): Boolean =
        runCatching { context.packageManager.getApplicationInfo(packageName, 0) }.isSuccess

    fun icon(context: Context, packageName: String): Drawable? =
        runCatching { context.packageManager.getApplicationIcon(packageName) }.getOrNull()
}

/** Called only by a deliberate button press. A launch is never proof of a block. */
internal fun Context.openSelectedApp(packageName: String): Boolean {
    return try {
        val intent = packageManager.getLaunchIntentForPackage(packageName) ?: return false
        startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
