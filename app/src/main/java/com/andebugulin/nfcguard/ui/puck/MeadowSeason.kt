package com.andebugulin.nfcguard.ui.puck

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import java.time.LocalDate

internal enum class MeadowSeason { SPRING, SUMMER, AUTUMN, WINTER }

/** Calendar default, independent of location, network access and the device's language. */
internal fun currentMeadowSeason(month: Int = LocalDate.now().monthValue): MeadowSeason = when (month) {
    in 3..5 -> MeadowSeason.SPRING
    in 6..8 -> MeadowSeason.SUMMER
    in 9..11 -> MeadowSeason.AUTUMN
    else -> MeadowSeason.WINTER
}

internal val LocalMeadowSeason = staticCompositionLocalOf { currentMeadowSeason() }
internal val LocalMeadowMotion = staticCompositionLocalOf { true }

/** Sky, distant hills, woods and foreground share one set of light and dark values. */
internal data class MeadowColors(
    val sky: Color,
    val horizon: Color,
    val hill: Color,
    val trees: Color,
    val bank: Color,
    val field: Color,
    val blades: Color,
    val tips: Color
)

private val springDay = MeadowColors(
    Color(0xFFC48C95), Color(0xFFFFDFAC), Color(0xFFC0C57D), Color(0xFF6C9F73),
    Color(0xFF44805D), Color(0xFF285945), Color(0xFF438766), Color(0xFF99C966)
)
private val springNight = MeadowColors(
    Color(0xFF494969), Color(0xFFB28A96), Color(0xFF63678A), Color(0xFF3D5265),
    Color(0xFF2C4A4F), Color(0xFF153539), Color(0xFF215647), Color(0xFF418071)
)
private val summerDay = MeadowColors(
    Color(0xFF80AC73), Color(0xFFE4E896), Color(0xFF89B365), Color(0xFF4B8758),
    Color(0xFF316B45), Color(0xFF215538), Color(0xFF397042), Color(0xFF7BAE51)
)
private val summerNight = MeadowColors(
    Color(0xFF28534E), Color(0xFF529487), Color(0xFF3E796C), Color(0xFF265D52),
    Color(0xFF18433A), Color(0xFF13372E), Color(0xFF23543D), Color(0xFF418058)
)
private val autumnDay = MeadowColors(
    Color(0xFFD88349), Color(0xFFFFDF80), Color(0xFFE7A04C), Color(0xFFAB5435),
    Color(0xFF814531), Color(0xFF483A2A), Color(0xFF96562E), Color(0xFFE3A64F)
)
private val autumnNight = MeadowColors(
    Color(0xFF413548), Color(0xFFD07959), Color(0xFF8C5551), Color(0xFF613F45),
    Color(0xFF423035), Color(0xFF28242B), Color(0xFF593630), Color(0xFFAE6440)
)
private val winterDay = MeadowColors(
    Color(0xFF7CA3BC), Color(0xFFFFE9CE), Color(0xFFE0EBF6), Color(0xFF789DA7),
    Color(0xFFBCD0DD), Color(0xFFD7E6EC), Color(0xFF4A8182), Color(0xFF98C4BC)
)
private val winterNight = MeadowColors(
    Color(0xFF244764), Color(0xFF89A4B7), Color(0xFF6885A0), Color(0xFF365E75),
    Color(0xFF476A83), Color(0xFF607F97), Color(0xFF244959), Color(0xFF538592)
)

internal fun MeadowSeason.colors(light: Float): MeadowColors {
    val night = when (this) {
        MeadowSeason.SPRING -> springNight
        MeadowSeason.SUMMER -> summerNight
        MeadowSeason.AUTUMN -> autumnNight
        MeadowSeason.WINTER -> winterNight
    }
    val day = when (this) {
        MeadowSeason.SPRING -> springDay
        MeadowSeason.SUMMER -> summerDay
        MeadowSeason.AUTUMN -> autumnDay
        MeadowSeason.WINTER -> winterDay
    }
    if (light == 0f) return night
    if (light == 1f) return day
    fun mix(a: Color, b: Color) = androidx.compose.ui.graphics.lerp(a, b, light)
    return MeadowColors(
        mix(night.sky, day.sky), mix(night.horizon, day.horizon),
        mix(night.hill, day.hill), mix(night.trees, day.trees),
        mix(night.bank, day.bank), mix(night.field, day.field),
        mix(night.blades, day.blades), mix(night.tips, day.tips)
    )
}
