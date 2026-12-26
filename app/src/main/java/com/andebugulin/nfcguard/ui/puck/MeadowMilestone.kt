package com.andebugulin.nfcguard.ui.puck

import androidx.annotation.StringRes
import com.andebugulin.nfcguard.R

/** Artwork is derived from the existing lifetime total. Missed days never remove a discovery. */
internal enum class MeadowMilestone(
    val sessions: Int,
    @StringRes val title: Int,
    @StringRes val discovery: Int
) {
    BLOOM(12, R.string.meadow_bloom, R.string.tap_flower),
    MUSHROOMS(13, R.string.meadow_mushrooms, R.string.meadow_found_mushrooms),
    CREEK(25, R.string.meadow_creek, R.string.meadow_found_creek),
    FOX(50, R.string.meadow_fox, R.string.meadow_found_fox),
    BRIDGE(100, R.string.meadow_bridge, R.string.meadow_found_bridge),
    SKY(365, R.string.meadow_rainbow, R.string.meadow_found_sky);

    @StringRes
    fun label(day: Boolean): Int = when {
        this == SKY && !day -> R.string.meadow_aurora
        this == FOX && !day -> R.string.meadow_fox_night
        else -> title
    }

    companion object {
        fun latest(count: Int) = entries.lastOrNull { count >= it.sessions }

        /** The hare visits again, but only the first visit earns a greeting. */
        @StringRes
        fun discoveryAt(count: Int): Int? = when (count) {
            MeadowDetails.FIRST_HARE -> R.string.meadow_found_hare
            else -> entries.firstOrNull { it.sessions == count }?.discovery
        }
    }
}

/** The launcher needs only the visible scene. Do not export the user's total to it. */
internal fun meadowScene(sessions: Int) =
    MeadowMilestone.latest(sessions)?.sessions ?: sessions.coerceAtLeast(0)
