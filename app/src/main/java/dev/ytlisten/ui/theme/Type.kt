@file:OptIn(ExperimentalTextApi::class)

package dev.ytlisten.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.ytlisten.R

private fun variable(res: Int, weight: Int) = Font(
    resId = res,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
)

/** Geist (SIL OFL 1.1), bundled as a variable font. */
val Geist = FontFamily(
    variable(R.font.geist, 400),
    variable(R.font.geist, 500),
    variable(R.font.geist, 600),
    variable(R.font.geist, 700),
)

/** Geist Mono for durations, counters and small caps labels. */
val GeistMono = FontFamily(
    variable(R.font.geist_mono, 400),
    variable(R.font.geist_mono, 500),
)

private val centered = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)

private fun sans(size: Int, line: Int, weight: Int, tracking: Float = 0f) = TextStyle(
    fontFamily = Geist,
    fontSize = size.sp,
    lineHeight = line.sp,
    fontWeight = FontWeight(weight),
    letterSpacing = tracking.em,
    lineHeightStyle = centered,
)

private fun mono(size: Int, line: Int, weight: Int, tracking: Float = 0f) = TextStyle(
    fontFamily = GeistMono,
    fontSize = size.sp,
    lineHeight = line.sp,
    fontWeight = FontWeight(weight),
    letterSpacing = tracking.em,
    fontFeatureSettings = "tnum",
    lineHeightStyle = centered,
)

@Immutable
data class SlateType(
    val display: TextStyle = sans(32, 38, 600, -0.03f),
    val headline: TextStyle = sans(22, 28, 600, -0.02f),
    val title: TextStyle = sans(17, 23, 500, -0.01f),
    val body: TextStyle = sans(15, 21, 400),
    val bodyStrong: TextStyle = sans(15, 20, 500, -0.005f),
    val small: TextStyle = sans(13, 18, 400),
    val button: TextStyle = sans(14, 18, 500),
    /** Section labels. Always rendered upper-case. */
    val overline: TextStyle = mono(11, 14, 500, 0.12f),
    val mono: TextStyle = mono(12, 16, 400),
    val monoSmall: TextStyle = mono(10, 13, 500, 0.04f),
    val monoLarge: TextStyle = mono(44, 52, 400, -0.04f),
)
