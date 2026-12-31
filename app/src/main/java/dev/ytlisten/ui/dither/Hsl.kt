package dev.ytlisten.ui.dither

import kotlin.math.abs
import kotlin.math.roundToInt

// The same arithmetic as androidx.core's ColorUtils, which only exists on Android.

/** Writes the hue (0..360), saturation and lightness (0..1) of an ARGB [color] into [out]. */
internal fun colorToHsl(color: Int, out: FloatArray) {
    val r = ((color ushr 16) and 255) / 255f
    val g = ((color ushr 8) and 255) / 255f
    val b = (color and 255) / 255f
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val delta = max - min
    val lightness = (max + min) / 2f
    var hue = 0f
    var saturation = 0f
    if (max != min) {
        hue = when (max) {
            r -> ((g - b) / delta) % 6f
            g -> (b - r) / delta + 2f
            else -> (r - g) / delta + 4f
        }
        saturation = delta / (1f - abs(2f * lightness - 1f))
    }
    hue = (hue * 60f) % 360f
    if (hue < 0f) hue += 360f
    out[0] = hue.coerceIn(0f, 360f)
    out[1] = saturation.coerceIn(0f, 1f)
    out[2] = lightness.coerceIn(0f, 1f)
}

/** The opaque ARGB color for a hue (0..360), saturation and lightness (0..1). */
internal fun hslToColor(hsl: FloatArray): Int {
    val (h, s, l) = hsl
    val c = (1f - abs(2f * l - 1f)) * s
    val m = l - 0.5f * c
    val x = c * (1f - abs((h / 60f % 2f) - 1f))
    val (r, g, b) = when (h.toInt() / 60) {
        0 -> Triple(c, x, 0f)
        1 -> Triple(x, c, 0f)
        2 -> Triple(0f, c, x)
        3 -> Triple(0f, x, c)
        4 -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    fun channel(value: Float) = (255 * (value + m)).roundToInt().coerceIn(0, 255)
    return (255 shl 24) or (channel(r) shl 16) or (channel(g) shl 8) or channel(b)
}
