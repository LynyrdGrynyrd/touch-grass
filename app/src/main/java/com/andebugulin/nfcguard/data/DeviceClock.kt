package com.andebugulin.nfcguard.data

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.annotation.VisibleForTesting
import androidx.core.content.edit
import com.andebugulin.nfcguard.ClockReading
import java.time.DateTimeException
import java.util.TimeZone
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Reads the clocks that [com.andebugulin.nfcguard.ClockGuard] compares. */
internal object DeviceClock {
    private const val PREFS_NAME = "boot_clock"
    private const val FIRST_READING = "first_reading"

    /** Robolectric's elapsed time stands still while the wall clock runs, so tests supply both. */
    @VisibleForTesting
    var read: (Context) -> ClockReading = ::readDevice

    private fun readDevice(context: Context): ClockReading {
        // In this order, a pause between two of these moves deadlines later, never
        // earlier. The next reading puts them back.
        val network = networkTime()
        val elapsed = SystemClock.elapsedRealtime()
        val wall = System.currentTimeMillis()
        val boot = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)
        return ClockReading(boot, elapsed, wall, TimeZone.getDefault().id, network)
    }

    /** Android's own network time. Setting the clock by hand does not move it. */
    private fun networkTime(): Long? {
        if (Build.VERSION.SDK_INT < 33) return null
        return try {
            SystemClock.currentNetworkTimeClock().millis()
        } catch (_: DateTimeException) {
            null // Not fetched since the phone started.
        }
    }

    /**
     * Keep the first reading of this boot. It runs before the phone is unlocked,
     * so nobody has reached the clock settings yet, and only device-protected
     * storage is open.
     */
    fun rememberBoot(context: Context) {
        bootPrefs(context).edit { putString(FIRST_READING, Json.encodeToString(read(context))) }
    }

    fun firstReading(context: Context, boot: Int): ClockReading? =
        bootPrefs(context).getString(FIRST_READING, null)
            ?.let { Json.decodeFromString<ClockReading>(it) }?.takeIf { it.boot == boot }

    private fun bootPrefs(context: Context) = context.createDeviceProtectedStorageContext()
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
