package dev.ytlisten.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import dev.ytlisten.core.ColorPalette
import dev.ytlisten.core.ThemeMode

/**
 * App colours shared by the player, the library and the settings previews.
 */
@Immutable
data class SlateColors(
    val isDark: Boolean,
    val bg: Color,
    val surface: Color,
    val raised: Color,
    val high: Color,
    val hairline: Color,
    val hairlineStrong: Color,
    val text: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    /** Foreground for highlights and fill for primary actions. */
    val accent: Color,
    val onAccent: Color,
    /** Accent at a whisper, for selected rows and chips. */
    val accentWash: Color,
    val danger: Color,
    val positive: Color,
)

val DarkSlate = SlateColors(
    isDark = true,
    bg = Color(0xFF0B0E12),
    surface = Color(0xFF11151B),
    raised = Color(0xFF171C24),
    high = Color(0xFF1E242E),
    hairline = Color(0xFF232A35),
    hairlineStrong = Color(0xFF333D4B),
    text = Color(0xFFE6EAF0),
    textSecondary = Color(0xFF9AA4B2),
    textTertiary = Color(0xFF6B7585),
    accent = Color(0xFFA9C1D9),
    onAccent = Color(0xFF0B0E12),
    accentWash = Color(0xFF18222D),
    danger = Color(0xFFD99A92),
    positive = Color(0xFF9DC2B0),
)

val LightSlate = SlateColors(
    isDark = false,
    bg = Color(0xFFF1F3F6),
    surface = Color(0xFFF9FAFB),
    raised = Color(0xFFFFFFFF),
    high = Color(0xFFE6EAEF),
    hairline = Color(0xFFDAE0E7),
    hairlineStrong = Color(0xFFC2CBD6),
    text = Color(0xFF12171E),
    textSecondary = Color(0xFF495466),
    textTertiary = Color(0xFF6F7A8A),
    accent = Color(0xFF39546E),
    onAccent = Color(0xFFF6F8FA),
    accentWash = Color(0xFFE1E8F0),
    danger = Color(0xFFA2483D),
    positive = Color(0xFF3C6E57),
)

val DarkGraphite = SlateColors(
    isDark = true,
    bg = Color(0xFF0E0E0F),
    surface = Color(0xFF141415),
    raised = Color(0xFF1A1A1C),
    high = Color(0xFF222224),
    hairline = Color(0xFF2A2A2D),
    hairlineStrong = Color(0xFF3B3B3F),
    text = Color(0xFFE8E8EA),
    textSecondary = Color(0xFFA1A1A6),
    textTertiary = Color(0xFF6F6F75),
    accent = Color(0xFFCACACF),
    onAccent = Color(0xFF0E0E0F),
    accentWash = Color(0xFF1E1E21),
    danger = Color(0xFFD99A92),
    positive = Color(0xFF9DC2B0),
)

val LightGraphite = SlateColors(
    isDark = false,
    bg = Color(0xFFF2F2F3),
    surface = Color(0xFFFAFAFA),
    raised = Color(0xFFFFFFFF),
    high = Color(0xFFE7E7E9),
    hairline = Color(0xFFDCDCDF),
    hairlineStrong = Color(0xFFC6C6CB),
    text = Color(0xFF161618),
    textSecondary = Color(0xFF4B4B52),
    textTertiary = Color(0xFF76767D),
    accent = Color(0xFF3A3A40),
    onAccent = Color(0xFFF7F7F8),
    accentWash = Color(0xFFE6E6E9),
    danger = Color(0xFFA2483D),
    positive = Color(0xFF3C6E57),
)

val DarkMoss = SlateColors(
    isDark = true,
    bg = Color(0xFF0B0F0D),
    surface = Color(0xFF111613),
    raised = Color(0xFF171E1A),
    high = Color(0xFF1E2621),
    hairline = Color(0xFF232C26),
    hairlineStrong = Color(0xFF344038),
    text = Color(0xFFE5ECE7),
    textSecondary = Color(0xFF9AA89F),
    textTertiary = Color(0xFF6B7A71),
    accent = Color(0xFFA9CDB4),
    onAccent = Color(0xFF0B0F0D),
    accentWash = Color(0xFF172219),
    danger = Color(0xFFD99A92),
    positive = Color(0xFFC4CF9E),
)

val LightMoss = SlateColors(
    isDark = false,
    bg = Color(0xFFF0F4F1),
    surface = Color(0xFFF8FAF8),
    raised = Color(0xFFFFFFFF),
    high = Color(0xFFE3EAE5),
    hairline = Color(0xFFD7E0DA),
    hairlineStrong = Color(0xFFBECBC2),
    text = Color(0xFF111814),
    textSecondary = Color(0xFF46554B),
    textTertiary = Color(0xFF6C7A71),
    accent = Color(0xFF3B5E48),
    onAccent = Color(0xFFF5F8F6),
    accentWash = Color(0xFFDFEAE2),
    danger = Color(0xFFA2483D),
    positive = Color(0xFF5A6B2E),
)

val DarkDune = SlateColors(
    isDark = true,
    bg = Color(0xFF100E0C),
    surface = Color(0xFF171411),
    raised = Color(0xFF1E1A16),
    high = Color(0xFF26211C),
    hairline = Color(0xFF2D2722),
    hairlineStrong = Color(0xFF3F372F),
    text = Color(0xFFEDE7E0),
    textSecondary = Color(0xFFABA195),
    textTertiary = Color(0xFF7B7268),
    accent = Color(0xFFD9BC9A),
    onAccent = Color(0xFF100E0C),
    accentWash = Color(0xFF241D16),
    danger = Color(0xFFE0998C),
    positive = Color(0xFFA9C29D),
)

val LightDune = SlateColors(
    isDark = false,
    bg = Color(0xFFF5F2EE),
    surface = Color(0xFFFBF9F6),
    raised = Color(0xFFFFFFFF),
    high = Color(0xFFECE6DF),
    hairline = Color(0xFFE1D9D0),
    hairlineStrong = Color(0xFFCDC2B5),
    text = Color(0xFF1C1712),
    textSecondary = Color(0xFF574C40),
    textTertiary = Color(0xFF7F7366),
    accent = Color(0xFF7A5532),
    onAccent = Color(0xFFFAF7F3),
    accentWash = Color(0xFFEFE4D8),
    danger = Color(0xFFA2483D),
    positive = Color(0xFF4A6B3C),
)

val DarkPlum = SlateColors(
    isDark = true,
    bg = Color(0xFF0E0C11),
    surface = Color(0xFF151219),
    raised = Color(0xFF1C1822),
    high = Color(0xFF241F2B),
    hairline = Color(0xFF2A2432),
    hairlineStrong = Color(0xFF3B3446),
    text = Color(0xFFEAE6F0),
    textSecondary = Color(0xFFA39CB0),
    textTertiary = Color(0xFF736C82),
    accent = Color(0xFFC3B4DB),
    onAccent = Color(0xFF0E0C11),
    accentWash = Color(0xFF201A2A),
    danger = Color(0xFFDE9A9F),
    positive = Color(0xFF9DC2B0),
)

val LightPlum = SlateColors(
    isDark = false,
    bg = Color(0xFFF3F1F6),
    surface = Color(0xFFFAF9FC),
    raised = Color(0xFFFFFFFF),
    high = Color(0xFFE8E4EE),
    hairline = Color(0xFFDDD8E5),
    hairlineStrong = Color(0xFFC7C0D3),
    text = Color(0xFF17131D),
    textSecondary = Color(0xFF4E4759),
    textTertiary = Color(0xFF766E83),
    accent = Color(0xFF5A4677),
    onAccent = Color(0xFFF8F6FA),
    accentWash = Color(0xFFE8E1F1),
    danger = Color(0xFFA2483D),
    positive = Color(0xFF3C6E57),
)

val DarkHarbor = SlateColors(
    isDark = true,
    bg = Color(0xFF0A0F10),
    surface = Color(0xFF101617),
    raised = Color(0xFF161E20),
    high = Color(0xFF1C2629),
    hairline = Color(0xFF212C2F),
    hairlineStrong = Color(0xFF314246),
    text = Color(0xFFE3ECEE),
    textSecondary = Color(0xFF96A8AC),
    textTertiary = Color(0xFF67797D),
    accent = Color(0xFF9CCFD2),
    onAccent = Color(0xFF0A0F10),
    accentWash = Color(0xFF142225),
    danger = Color(0xFFD99A92),
    positive = Color(0xFFB4C99A),
)

val LightHarbor = SlateColors(
    isDark = false,
    bg = Color(0xFFEEF4F4),
    surface = Color(0xFFF8FBFB),
    raised = Color(0xFFFFFFFF),
    high = Color(0xFFE0E9EA),
    hairline = Color(0xFFD3DFE0),
    hairlineStrong = Color(0xFFB9CACC),
    text = Color(0xFF0F181A),
    textSecondary = Color(0xFF435659),
    textTertiary = Color(0xFF697C7F),
    accent = Color(0xFF2E5F64),
    onAccent = Color(0xFFF4F9F9),
    accentWash = Color(0xFFDAE9EA),
    danger = Color(0xFFA2483D),
    positive = Color(0xFF4A6B3C),
)

// The brighter accents keep neutral text and feedback colours from their base palettes.
val DarkRose = DarkPlum.copy(
    bg = Color(0xFF160F13), surface = Color(0xFF21161B), raised = Color(0xFF2D1E24), high = Color(0xFF3E2931),
    hairline = Color(0xFF422C34), hairlineStrong = Color(0xFF65404C), text = Color(0xFFFFF3F5),
    textSecondary = Color(0xFFD4B6C1), textTertiary = Color(0xFFB1919D),
    accent = Color(0xFFFF9FBA), onAccent = Color(0xFF32101C), accentWash = Color(0xFF482333),
)
val LightRose = LightPlum.copy(
    bg = Color(0xFFFFF6F7), surface = Color(0xFFFFFBFC), raised = Color.White, high = Color(0xFFF4E1E7),
    hairline = Color(0xFFEBD9DE), hairlineStrong = Color(0xFFD9B6C1), text = Color(0xFF27151D),
    textSecondary = Color(0xFF684956), textTertiary = Color(0xFF795966),
    accent = Color(0xFFAD2758), onAccent = Color.White, accentWash = Color(0xFFFFDEE8),
)
val DarkCobalt = DarkSlate.copy(
    bg = Color(0xFF080D1A), surface = Color(0xFF10182B), raised = Color(0xFF18233B), high = Color(0xFF213053),
    hairline = Color(0xFF253453), hairlineStrong = Color(0xFF3B507F), text = Color(0xFFF0F4FF),
    textSecondary = Color(0xFFB5C3E2), textTertiary = Color(0xFF8D9EC6),
    accent = Color(0xFF92B7FF), onAccent = Color(0xFF081737), accentWash = Color(0xFF1B3365),
)
val LightCobalt = LightSlate.copy(
    bg = Color(0xFFF4F7FF), surface = Color(0xFFFAFBFF), raised = Color.White, high = Color(0xFFE4EBFC),
    hairline = Color(0xFFD3DFF8), hairlineStrong = Color(0xFFB2C3E7), text = Color(0xFF0F1B39),
    textSecondary = Color(0xFF3E5077), textTertiary = Color(0xFF56688C),
    accent = Color(0xFF174FD0), onAccent = Color.White, accentWash = Color(0xFFDDE8FF),
)
val DarkCitrus = DarkMoss.copy(
    bg = Color(0xFF10120C), surface = Color(0xFF181B12), raised = Color(0xFF22261A), high = Color(0xFF303523),
    hairline = Color(0xFF363C29), hairlineStrong = Color(0xFF4F5939), text = Color(0xFFF7FBEF),
    textSecondary = Color(0xFFC5CEB4), textTertiary = Color(0xFF9DA889),
    accent = Color(0xFFC4F563), onAccent = Color(0xFF142000), accentWash = Color(0xFF304112),
)
val LightCitrus = LightMoss.copy(
    bg = Color(0xFFFAFCEF), surface = Color(0xFFFEFFF7), raised = Color.White, high = Color(0xFFEAF0D7),
    hairline = Color(0xFFDBE4C2), hairlineStrong = Color(0xFFBCC99A), text = Color(0xFF1B210B),
    textSecondary = Color(0xFF475430), textTertiary = Color(0xFF5E6B48),
    accent = Color(0xFF46670B), onAccent = Color.White, accentWash = Color(0xFFE1F4B9),
)

/** Dark with true black underneath, for OLED screens: every surface steps down one level. */
fun SlateColors.blackened(): SlateColors = copy(
    bg = Color.Black,
    surface = bg,
    raised = surface,
    high = raised,
    onAccent = Color.Black,
)

/** Display name and the light/dark pair of each palette. */
val ColorPalette.label: String
    get() = name.lowercase().replaceFirstChar { it.uppercase() }

fun ColorPalette.variant(dark: Boolean): SlateColors = when (this) {
    ColorPalette.SLATE -> if (dark) DarkSlate else LightSlate
    ColorPalette.GRAPHITE -> if (dark) DarkGraphite else LightGraphite
    ColorPalette.MOSS -> if (dark) DarkMoss else LightMoss
    ColorPalette.DUNE -> if (dark) DarkDune else LightDune
    ColorPalette.PLUM -> if (dark) DarkPlum else LightPlum
    ColorPalette.HARBOR -> if (dark) DarkHarbor else LightHarbor
    ColorPalette.ROSE -> if (dark) DarkRose else LightRose
    ColorPalette.COBALT -> if (dark) DarkCobalt else LightCobalt
    ColorPalette.CITRUS -> if (dark) DarkCitrus else LightCitrus
}

/** The colors for a palette in a theme mode, given whether the system is currently dark. */
fun slateColors(palette: ColorPalette, mode: ThemeMode, systemDark: Boolean): SlateColors = when (mode) {
    ThemeMode.SYSTEM -> palette.variant(systemDark)
    ThemeMode.LIGHT -> palette.variant(false)
    ThemeMode.DARK -> palette.variant(true)
    ThemeMode.BLACK -> palette.variant(true).blackened()
}
