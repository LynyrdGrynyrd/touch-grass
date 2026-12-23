package com.andebugulin.nfcguard.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** Shared semantic colors for Touch Grass screens. */
object GuardianTheme {

    // ============ BACKGROUNDS ============
    val BackgroundPrimary = GrassPalette.Night
    val BackgroundSurface = GrassPalette.Panel
    val BackgroundSurfaceVariant = GrassPalette.Moss
    val SurfaceDim = GrassPalette.Moss

    // ============ TEXT COLORS ============
    val TextPrimary = GrassPalette.Cream
    val TextSecondary = GrassPalette.Fog
    val TextTertiary = GrassPalette.Muted
    val TextDisabled = GrassPalette.Low

    // ============ INTERACTIVE ELEMENTS ============
    val ButtonPrimary = GrassPalette.Lime
    val ButtonPrimaryText = GrassPalette.Night
    val ButtonSecondary = GrassPalette.Night
    val ButtonSecondaryText = GrassPalette.Cream
    val ButtonDisabledContainer = GrassPalette.Moss
    val ButtonDisabledText = GrassPalette.Muted

    // ============ BORDERS & DIVIDERS ============
    val BorderFocused = GrassPalette.Lime
    val BorderUnfocused = GrassPalette.Muted
    val BorderSubtle = GrassPalette.Line
    val Divider = GrassPalette.Line

    // ============ STATUS COLORS ============
    val StatusActive = GrassPalette.Lime
    val StatusActiveText = GrassPalette.Night
    val StatusActiveIndicator = GrassPalette.Night

    val StatusInactive = GrassPalette.Panel
    val StatusInactiveText = GrassPalette.Cream

    val StatusDeactivated = GrassPalette.Night
    val StatusDeactivatedText = GrassPalette.Fog
    val StatusDeactivatedBorder = GrassPalette.Line

    // ============ SEMANTIC COLORS ============
    val Error = Color(0xFF8B0000)                 // Red - errors, delete actions
    val ErrorDark = Color(0xFF8B0000)             // Dark red - error backgrounds
    val ErrorText = Color(0xFFFF8888)             // Soft pink - error text on dark snackbars/dialogs
    val ErrorTextEmphasized = Color(0xFFFF6666)   // Brighter pink - emphasized error text
    val Warning = Color(0xFFFFDD88)               // Yellow - warnings
    val WarningBackground = Color(0xFF1A1A00)     // Dark yellow - warning backgrounds
    val WarningAccent = Color(0xFFFFAA00)         // Amber - alternate warning accent (dialog highlights)
    val WarningAccentDim = Color(0xFF555500)      // Dark olive - warning border on dark surface
    val WarningTextMuted = Color(0xFF999966)      // Muted olive - muted warning text
    val Success = GrassPalette.Lime
    val SuccessBackground = GrassPalette.Panel
    val HighlightAccent = Color(0xFFFF9800)       // Orange - in-card warning accent (default)
    val HighlightAccentEmphasized = Color(0xFFE65100) // Deeper orange - same accent when selected
    val TerminalGreen = GrassPalette.Lime
    val TerminalYellow = GrassPalette.Amber
    val TerminalRed = GrassPalette.Coral

    // ============ LIGHT-SURFACE PALETTE ============
    // Supporting colors for bright selected cards and inputs.
    val OnLightSurfaceSecondaryText = GrassPalette.OnLimeMuted
    val OnLightSurfaceBorder = GrassPalette.OnLimeMuted

    // ============ DIALOG BORDERS ============
    val DialogBorderDelete = GrassPalette.ErrorLine
    val DialogBorderEdit = GrassPalette.Line
    val DialogBorderWarning = GrassPalette.WarningLine
    val DialogBorderInfo = GrassPalette.Line
    val DialogBorderWidth = 2.dp                  // Border thickness

    // ============ ICONS ============
    val IconPrimary = GrassPalette.Lime
    val IconSecondary = GrassPalette.Fog
    val IconDisabled = GrassPalette.Low

    // ============ INPUT FIELDS ============
    val InputBackground = GrassPalette.Night
    val InputText = GrassPalette.Cream
    val InputCursor = GrassPalette.Lime
    val InputPlaceholder = GrassPalette.Fog

    // ============ SPECIAL ELEMENTS ============
    val NfcIcon = GrassPalette.Lime
    val NfcIconSubtle = GrassPalette.Fog
    val OverlayBackground = Color(0x88000000)     // Semi-transparent black - overlays

    // ============ BLOCKER SCREEN ============
    val BlockerBackground = GrassPalette.Night
    val BlockerText = GrassPalette.Cream
    val BlockerSubtext = GrassPalette.Fog
}

/** Shared Touch Grass palette across the app. */
internal object GrassPalette {
    val Night = Color(0xFF0D1712)
    val Panel = Color(0xFF1B3024)
    val Moss = Color(0xFF233D2F)
    val Lime = Color(0xFFC8F36C)
    val Cream = Color(0xFFF2F6E9)
    val Fog = Color(0xFFBACBBB)
    val OnLimeMuted = Color(0xFF34451F)
    val Muted = Color(0xFF9CAF9E)
    val Low = Color(0xFF718674)
    val Line = Color(0xFF486451)
    val Amber = Color(0xFFFFD17C)
    val Coral = Color(0xFFFF9790)
    val WarningLine = Color(0xFF8A6835)
    val ErrorLine = Color(0xFF914943)
}
