package com.andebugulin.nfcguard.service

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.andebugulin.nfcguard.BlockMode
import com.andebugulin.nfcguard.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class NotificationAppSummaryTest {
    @Test fun onlyListedAppsNeedPackageLookups() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        for (mode in BlockMode.entries) for (size in listOf(0, 7, 8, 200)) {
            val packages = (size downTo 1).map { "app$it" }.toSet()
            var lookups = 0
            val text = context.notificationAppSummary(packages, mode) { lookups++; it }
            assertEquals(if (size <= 7) size else 0, lookups)
            val allow = mode == BlockMode.ALLOW_SELECTED
            val expected = when {
                size == 0 -> if (allow) context.getString(R.string.notif_blocking_all) else null
                size == 7 -> context.getString(
                    if (allow) R.string.notif_only_allowed_list else R.string.notif_blocking_list,
                    packages.sorted().joinToString(", ")
                )
                else -> context.resources.getQuantityString(
                    if (allow) R.plurals.notif_only_allowed_count else R.plurals.notif_blocking_count, size, size
                )
            }
            assertEquals(expected, text)
        }
    }
}
