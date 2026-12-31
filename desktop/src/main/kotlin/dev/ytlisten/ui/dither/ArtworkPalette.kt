package dev.ytlisten.ui.dither

import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * androidx.palette's median cut and swatch scoring, which need an Android Bitmap, on plain pixels. The steps and their
 * order follow the original, so a cover gets the same accent here as on the phone.
 */
internal object ArtworkPalette {
    private const val MAX_COLORS = 16
    private const val MAX_AREA = 112 * 112

    private class Swatch(val rgb: Int, val population: Int) {
        val hsl = FloatArray(3).also { colorToHsl(rgb, it) }
    }

    private class Target(
        val saturation: ClosedFloatingPointRange<Float>,
        val idealSaturation: Float,
        val lightness: ClosedFloatingPointRange<Float>,
        val idealLightness: Float,
    )

    private val vibrantSaturation = 0.35f..1f
    private val mutedSaturation = 0f..0.4f
    private val light = 0.55f..1f
    private val normal = 0.3f..0.7f
    private val dark = 0f..0.45f

    private val vibrant = Target(vibrantSaturation, 1f, normal, 0.5f)
    private val muted = Target(mutedSaturation, 0.3f, normal, 0.5f)
    private val darkMuted = Target(mutedSaturation, 0.3f, dark, 0.26f)

    /** In the order swatches are handed out: a colour taken by one target isn't offered to the next. */
    private val targets = listOf(
        Target(vibrantSaturation, 1f, light, 0.74f),
        vibrant,
        Target(vibrantSaturation, 1f, dark, 0.26f),
        Target(mutedSaturation, 0.3f, light, 0.74f),
        muted,
        darkMuted,
    )

    /** The vibrant, muted, dark muted or else most common colour, as ARGB. */
    fun hue(pixels: IntArray, width: Int, height: Int): Int? {
        val swatches = Quantizer(reduced(pixels, width, height)).swatches()
        val dominant = swatches.maxByOrNull { it.population } ?: return null
        val used = HashSet<Int>()
        val selected = HashMap<Target, Swatch>()
        for (target in targets) {
            val best = swatches
                .filter { it.hsl[1] in target.saturation && it.hsl[2] in target.lightness && it.rgb !in used }
                .maxByOrNull { score(it, target, dominant.population) } ?: continue
            used += best.rgb
            selected[target] = best
        }
        return (selected[vibrant] ?: selected[muted] ?: selected[darkMuted] ?: dominant).rgb
    }

    private fun score(swatch: Swatch, target: Target, mostCommon: Int): Float =
        0.24f * (1f - abs(swatch.hsl[1] - target.idealSaturation)) +
            0.52f * (1f - abs(swatch.hsl[2] - target.idealLightness)) +
            0.24f * (swatch.population / mostCommon.toFloat())

    /** Nearest-neighbour samples of a picture larger than the area the palette works on. */
    private fun reduced(pixels: IntArray, width: Int, height: Int): IntArray {
        val area = width * height
        if (area <= MAX_AREA) return pixels
        val scale = sqrt(MAX_AREA / area.toDouble())
        val w = ceil(width * scale).toInt()
        val h = ceil(height * scale).toInt()
        return IntArray(w * h) { i ->
            val x = ((i % w + 0.5f) * width / w).toInt().coerceAtMost(width - 1)
            val y = ((i / w + 0.5f) * height / h).toInt().coerceAtMost(height - 1)
            pixels[y * width + x]
        }
    }

    private const val RED = 10
    private const val GREEN = 5
    private const val BLUE = 0

    private fun channel(color: Int, shift: Int) = (color shr shift) and 31

    /** Widens a 15-bit color. The low bits stay empty, as in the original. */
    private fun toArgb(red: Int, green: Int, blue: Int): Int =
        (255 shl 24) or (red shl 19) or (green shl 11) or (blue shl 3)

    /** Near-black, near-white and skin-like tones say little about a cover. */
    private fun ignored(hsl: FloatArray): Boolean =
        hsl[2] >= 0.95f || hsl[2] <= 0.05f || (hsl[0] in 10f..37f && hsl[1] <= 0.82f)

    private class Quantizer(pixels: IntArray) {
        private val histogram = IntArray(1 shl 15)
        private val colors: IntArray

        init {
            for (p in pixels) {
                histogram[(((p shr 19) and 31) shl RED) or (((p shr 11) and 31) shl GREEN) or ((p shr 3) and 31)]++
            }
            val hsl = FloatArray(3)
            for (color in histogram.indices) {
                if (histogram[color] == 0) continue
                colorToHsl(toArgb(channel(color, RED), channel(color, GREEN), channel(color, BLUE)), hsl)
                if (ignored(hsl)) histogram[color] = 0
            }
            colors = histogram.indices.filter { histogram[it] > 0 }.toIntArray()
        }

        fun swatches(): List<Swatch> {
            if (colors.size <= MAX_COLORS) {
                return colors.map {
                    Swatch(toArgb(channel(it, RED), channel(it, GREEN), channel(it, BLUE)), histogram[it])
                }
            }
            val boxes = PriorityQueue<Box>(MAX_COLORS) { a, b -> b.volume - a.volume }
            boxes.offer(Box(0, colors.size - 1))
            while (boxes.size < MAX_COLORS) {
                val box = boxes.poll() ?: break
                // The original drops a box it cannot split, and stops there.
                if (box.last == box.first) break
                boxes.offer(box.split())
                boxes.offer(box)
            }
            return boxes.map { it.average() }.filterNot { ignored(it.hsl) }
        }

        /** The colors from [first] to [last], both included. */
        private inner class Box(val first: Int, var last: Int) {
            private var population = 0
            private val low = IntArray(3)
            private val high = IntArray(3)

            init { fit() }

            val volume: Int get() = (high[0] - low[0] + 1) * (high[1] - low[1] + 1) * (high[2] - low[2] + 1)

            private fun fit() {
                population = 0
                low.fill(Int.MAX_VALUE)
                high.fill(Int.MIN_VALUE)
                for (i in first..last) {
                    val color = colors[i]
                    population += histogram[color]
                    for (c in CHANNELS.indices) {
                        val value = channel(color, CHANNELS[c])
                        low[c] = minOf(low[c], value)
                        high[c] = maxOf(high[c], value)
                    }
                }
            }

            /** Keeps the lower half of this box and returns the upper. */
            fun split(): Box {
                val at = splitPoint()
                val upper = Box(at + 1, last)
                last = at
                fit()
                return upper
            }

            private fun splitPoint(): Int {
                val red = high[0] - low[0]
                val green = high[1] - low[1]
                val blue = high[2] - low[2]
                val longest = when {
                    red >= green && red >= blue -> RED
                    green >= red && green >= blue -> GREEN
                    else -> BLUE
                }
                sort(longest)
                val middle = population / 2
                var count = 0
                for (i in first..last) {
                    count += histogram[colors[i]]
                    if (count >= middle) return minOf(last - 1, i)
                }
                return first
            }

            /** Sorts by one channel first, by swapping it with red for the sort. */
            private fun sort(shift: Int) {
                swapWithRed(shift)
                colors.sort(first, last + 1)
                swapWithRed(shift)
            }

            private fun swapWithRed(shift: Int) {
                if (shift == RED) return
                val other = if (shift == GREEN) BLUE else GREEN
                for (i in first..last) {
                    val color = colors[i]
                    colors[i] = (channel(color, shift) shl RED) or (channel(color, RED) shl shift) or
                        (channel(color, other) shl other)
                }
            }

            fun average(): Swatch {
                val sums = IntArray(3)
                for (i in first..last) {
                    val color = colors[i]
                    for (c in CHANNELS.indices) sums[c] += histogram[color] * channel(color, CHANNELS[c])
                }
                fun mean(c: Int) = (sums[c] / population.toFloat()).roundToInt()
                return Swatch(toArgb(mean(0), mean(1), mean(2)), population)
            }
        }
    }

    private val CHANNELS = intArrayOf(RED, GREEN, BLUE)
}
