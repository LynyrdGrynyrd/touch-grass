package com.andebugulin.nfcguard.ui

import android.content.Context
import android.os.Build
import android.view.accessibility.AccessibilityManager

/** Only presentation time changes. Deadlines and enforcement confirmation stay independent. */
internal fun Context.noticeDurationMillis(base: Int, actionable: Boolean): Long {
    if (Build.VERSION.SDK_INT < 29) return base.toLong()
    val manager = getSystemService(AccessibilityManager::class.java) ?: return base.toLong()
    val flags = AccessibilityManager.FLAG_CONTENT_TEXT or
        if (actionable) AccessibilityManager.FLAG_CONTENT_CONTROLS else 0
    return manager.getRecommendedTimeoutMillis(base, flags).coerceAtLeast(base).toLong()
}
