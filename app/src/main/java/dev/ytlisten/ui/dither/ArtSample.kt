package dev.ytlisten.ui.dither

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import dev.ytlisten.ui.components.artworkModel
import dev.ytlisten.ui.theme.SlateColors
import kotlin.math.hypot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A tiny, soft copy of a piece of artwork plus the muted hue found in it. */
@Immutable
class ArtSample(val bitmap: Bitmap, val hue: Int?) {
    /** The artwork hue flattened to a quiet tone that sits well in the slate palette. */
    fun tone(colors: SlateColors): Color {
        val base = hue ?: return if (colors.isDark) Color(0xFF2A3644) else Color(0xFFC3CFDB)
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(base, hsl)
        hsl[1] = (hsl[1] * 0.55f).coerceAtMost(0.26f)
        hsl[2] = if (colors.isDark) 0.23f else 0.78f
        return Color(ColorUtils.HSLToColor(hsl))
    }
}

object ArtSampler {
    const val SIZE = 48
    private val cache = LruCache<String, ArtSample>(40)

    fun cached(key: String): ArtSample? = cache.get(key)

    suspend fun load(context: Context, source: String?, seed: String): ArtSample {
        val key = source ?: "seed:$seed"
        cache.get(key)?.let { return it }
        val loaded = source?.let { fromImage(context, it) }
        val sample = loaded ?: synthetic(seed)
        // Only cache real artwork under its source, so a failed load can be retried.
        if (loaded != null || source == null) cache.put(key, sample)
        return sample
    }

    private suspend fun fromImage(context: Context, source: String): ArtSample? =
        withContext(Dispatchers.IO) {
            try {
                val request = ImageRequest.Builder(context)
                    .data(artworkModel(source))
                    .size(128)
                    .allowHardware(false)
                    .build()
                val result = SingletonImageLoader.get(context).execute(request) as? SuccessResult
                    ?: return@withContext null
                val full = result.image.toBitmap()
                val soft = soften(full)
                val palette = Palette.from(full).maximumColorCount(16).generate()
                val swatch = palette.mutedSwatch ?: palette.darkMutedSwatch
                    ?: palette.vibrantSwatch ?: palette.dominantSwatch
                ArtSample(soft, swatch?.rgb)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }

    /** Downscale in two steps so the result reads as blurred without a blur pass. */
    private fun soften(source: Bitmap): Bitmap {
        val side = minOf(source.width, source.height)
        val square = Bitmap.createBitmap(source, (source.width - side) / 2, (source.height - side) / 2, side, side)
        val tiny = Bitmap.createScaledBitmap(square, 16, 16, true)
        val out = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(tiny, null, android.graphics.Rect(0, 0, SIZE, SIZE), paint)
        paint.alpha = 110
        canvas.drawBitmap(square, null, android.graphics.Rect(0, 0, SIZE, SIZE), paint)
        return out
    }

    /** Deterministic soft shapes for tracks without usable artwork. */
    private fun synthetic(seed: String): ArtSample {
        var h = seed.hashCode()
        fun next(): Float {
            h = h * 1103515245 + 12345
            return ((h ushr 16) and 0x7fff) / 32767f
        }
        val blobs = List(3) { floatArrayOf(next() * SIZE, next() * SIZE, SIZE * (0.3f + next() * 0.45f)) }
        val pixels = IntArray(SIZE * SIZE)
        for (y in 0 until SIZE) for (x in 0 until SIZE) {
            var v = 0.08f
            for (b in blobs) {
                val d = hypot(x - b[0], y - b[1]) / b[2]
                if (d < 1f) v += (1f - d) * (1f - d) * 0.9f
            }
            val g = (v.coerceAtMost(1f) * 255).toInt()
            pixels[y * SIZE + x] = android.graphics.Color.rgb(g, g, g)
        }
        return ArtSample(Bitmap.createBitmap(pixels, SIZE, SIZE, Bitmap.Config.ARGB_8888), null)
    }
}

@Composable
fun rememberArtSample(source: String?, seed: String): ArtSample? {
    val context = LocalContext.current
    val sample by produceState(ArtSampler.cached(source ?: "seed:$seed"), source, seed) {
        value = ArtSampler.load(context.applicationContext, source, seed)
    }
    return sample
}
