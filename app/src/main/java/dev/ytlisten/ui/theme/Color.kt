package dev.ytlisten.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * The slate palette. Cool, flat, quiet: depth comes from one-step surface changes and 1px
 * hairlines, never from shadows or gradients.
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
    /** The single accent: a desaturated cool tone. */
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
