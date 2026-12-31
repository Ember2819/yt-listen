@file:OptIn(ExperimentalTextApi::class)

package dev.ytlisten.ui.theme

import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font

// Skia caches a typeface by resource and weight, so each weight here has its own variation.
private fun variable(resource: String, weight: Int) = Font(
    resource = resource,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
)

internal fun geist(weight: Int) = variable("font/geist.ttf", weight)
internal fun geistMono(weight: Int) = variable("font/geist_mono.ttf", weight)
