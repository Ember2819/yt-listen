package dev.ytlisten.ui.dither

import androidx.collection.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import dev.ytlisten.ui.theme.imageBitmapOf
import kotlin.math.pow
import kotlin.math.roundToInt

/** Ordered (Bayer) dithering primitives shared by every effect in the app. */
object Bayer {
    private val matrix8: IntArray = build(8)

    private fun build(n: Int): IntArray {
        var size = 1
        var m = intArrayOf(0)
        while (size < n) {
            val next = IntArray(size * size * 4)
            val s2 = size * 2
            for (y in 0 until size) for (x in 0 until size) {
                val v = m[y * size + x] * 4
                next[y * s2 + x] = v
                next[y * s2 + x + size] = v + 2
                next[(y + size) * s2 + x] = v + 3
                next[(y + size) * s2 + x + size] = v + 1
            }
            m = next
            size = s2
        }
        return m
    }

    /** Threshold in (0, 1) for the cell at [x], [y]. */
    fun threshold(x: Int, y: Int): Float = (matrix8[(y and 7) * 8 + (x and 7)] + 0.5f) / 64f

    /** AGSL (and SkSL) implementation of the same 8x8 matrix, to prepend to shaders. */
    const val AGSL = """
        float bayer2(float2 a) { a = floor(a); return fract(a.x * 0.5 + a.y * a.y * 0.75); }
        float bayer4(float2 a) { return bayer2(a * 0.5) * 0.25 + bayer2(a); }
        float bayer8(float2 a) { return bayer4(a * 0.5) * 0.25 + bayer2(a) + 0.0078125; }
    """
}

/** Which side of a ramp tile is solid. */
enum class DitherEdge { Top, Bottom, Left, Right }

/**
 * Pre-rendered threshold-pattern bitmaps. They work on every API level, are drawn 1:1 with
 * device pixels (so they stay crisp) and are cached, so effects cost one textured rect.
 */
internal object DitherTiles {
    private data class Key(val kind: Int, val color: Int, val cell: Int, val a: Int, val b: Int = 0)

    private val cache = object : LruCache<Key, ImageBitmap>(4 * 1024 * 1024) {
        override fun sizeOf(key: Key, value: ImageBitmap) = value.width * value.height * 4
    }

    private inline fun cached(key: Key, create: () -> ImageBitmap): ImageBitmap =
        cache.get(key) ?: create().also { cache.put(key, it) }

    private inline fun render(widthCells: Int, heightCells: Int, cell: Int, color: Int, on: (Int, Int) -> Boolean): ImageBitmap {
        val w = widthCells * cell
        val h = heightCells * cell
        val pixels = IntArray(w * h)
        for (cy in 0 until heightCells) for (cx in 0 until widthCells) {
            if (!on(cx, cy)) continue
            for (py in 0 until cell) {
                val row = (cy * cell + py) * w + cx * cell
                pixels.fill(color, row, row + cell)
            }
        }
        return imageBitmapOf(pixels, w, h)
    }

    /** A repeating tile with roughly [density] (0..1) of its cells filled. */
    fun density(color: Int, cell: Int, density: Float): ImageBitmap {
        val level = (density.coerceIn(0f, 1f) * 64).roundToInt()
        return cached(Key(0, color, cell, level)) {
            render(8, 8, cell, color) { x, y -> Bayer.threshold(x, y) < level / 64f }
        }
    }

    /**
     * A fade that is solid at [edge] and dissolves away from it over [length] cells. [peak] (0..1) is the density
     * it starts from. [phase] shifts the pattern along the ramp by that many cells, so a ramp drawn [phase] cells
     * into a grid lines up with a [density] tile drawn from the grid's start.
     */
    fun ramp(color: Int, cell: Int, length: Int, edge: DitherEdge, peak: Float = 1f, phase: Int = 0): ImageBitmap {
        val n = length.coerceIn(2, 256)
        val level = (peak.coerceIn(0f, 1f) * 64).roundToInt()
        val shift = phase and 7
        return cached(Key(1 + edge.ordinal, color, cell, n, level * 8 + shift)) {
            val vertical = edge == DitherEdge.Top || edge == DitherEdge.Bottom
            val reversed = edge == DitherEdge.Bottom || edge == DitherEdge.Right
            render(if (vertical) 8 else n, if (vertical) n else 8, cell, color) { x, y ->
                val i = if (vertical) y else x
                val t = (if (reversed) n - 1 - i else i) / (n - 1f)
                val threshold = if (vertical) Bayer.threshold(x, y + shift) else Bayer.threshold(x + shift, y)
                threshold < level / 64f * (1f - t).pow(1.35f)
            }
        }
    }

    const val SHIMMER_CELLS = 128

    /** A horizontally repeating density wave used by loading placeholders. */
    fun shimmer(color: Int, cell: Int): ImageBitmap = cached(Key(9, color, cell, 0)) {
        render(SHIMMER_CELLS, 8, cell, color) { x, y ->
            val t = x / SHIMMER_CELLS.toFloat()
            val d = ((t - 0.5f) / 0.22f).let { 1f - it * it }.coerceAtLeast(0f)
            Bayer.threshold(x, y) < 0.07f + 0.42f * d * d
        }
    }
}
