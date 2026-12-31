package dev.ytlisten.ui.dither

import androidx.collection.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import dev.ytlisten.platform.LocalPlatformContext
import dev.ytlisten.platform.PlatformContext
import dev.ytlisten.platform.applicationContext
import dev.ytlisten.ui.components.artworkModel
import dev.ytlisten.ui.theme.SlateColors
import dev.ytlisten.ui.theme.blurred
import dev.ytlisten.ui.theme.imageBitmapOf
import dev.ytlisten.ui.theme.loadImage
import kotlin.math.hypot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A tiny, soft copy of a piece of artwork plus the muted hue found in it. */
@Immutable
class ArtSample(val bitmap: ImageBitmap, val hue: Int?) {
    /** The artwork hue flattened to a quiet tone that sits well in the slate palette. */
    fun tone(colors: SlateColors): Color {
        val base = hue ?: return colors.accent
        val hsl = FloatArray(3)
        colorToHsl(base, hsl)
        if (hsl[1] < 0.09f) return colors.accent
        hsl[1] = hsl[1].coerceIn(0.38f, 0.75f)
        hsl[2] = if (colors.isDark) 0.73f else 0.36f
        return Color(hslToColor(hsl))
    }
}

object ArtSampler {
    const val SIZE = 48
    private val cache = LruCache<String, ArtSample>(40)

    fun cached(key: String): ArtSample? = cache.get(key)

    suspend fun load(context: PlatformContext, source: String?, seed: String): ArtSample {
        val key = source ?: "seed:$seed"
        cache.get(key)?.let { return it }
        val loaded = source?.let { fromImage(context, it) }
        val sample = loaded ?: withContext(Dispatchers.Default) { synthetic(seed) }
        // Only cache real artwork under its source, so a failed load can be retried.
        if (loaded != null || source == null) cache.put(key, sample)
        return sample
    }

    private suspend fun fromImage(context: PlatformContext, source: String): ArtSample? =
        withContext(Dispatchers.IO) {
            try {
                val full = loadImage(context, artworkModel(source)) { size(128) } ?: return@withContext null
                ArtSample(blurred(squareThumbnail(full, SIZE), 4), artworkHue(full))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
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
            pixels[y * SIZE + x] = (255 shl 24) or (g shl 16) or (g shl 8) or g
        }
        return ArtSample(imageBitmapOf(pixels, SIZE, SIZE), null)
    }
}

@Composable
fun rememberArtSample(source: String?, seed: String): ArtSample? {
    val context = LocalPlatformContext.current
    val sample by produceState(ArtSampler.cached(source ?: "seed:$seed"), source, seed) {
        value = ArtSampler.load(applicationContext(context), source, seed)
    }
    return sample
}
