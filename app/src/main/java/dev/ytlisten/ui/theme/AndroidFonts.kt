@file:OptIn(ExperimentalTextApi::class)

package dev.ytlisten.ui.theme

import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import dev.ytlisten.R

private fun variable(res: Int, weight: Int) = Font(
    resId = res,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
)

internal fun geist(weight: Int): Font = variable(R.font.geist, weight)
internal fun geistMono(weight: Int): Font = variable(R.font.geist_mono, weight)
