package dev.ytlisten.ui.dither

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.palette.graphics.Palette
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import design.dither.dither.ArtSample
import design.dither.dither.ArtSample.Companion.SIZE
import dev.ytlisten.ui.components.artworkModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Loads artwork into the [ArtSample]s the backdrop draws from. The hue comes from Palette's muted swatch rather than
 * [ArtSample.from], which picks a different one.
 */
object ArtSampler {
    private val cache = LruCache<String, ArtSample>(40)

    fun cached(key: String): ArtSample? = cache.get(key)

    suspend fun load(context: Context, source: String?, seed: String): ArtSample {
        val key = source ?: "seed:$seed"
        cache.get(key)?.let { return it }
        val loaded = source?.let { fromImage(context, it) }
        val sample = loaded ?: ArtSample.synthetic(seed)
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
}

@Composable
fun rememberArtSample(source: String?, seed: String): ArtSample? {
    val context = LocalContext.current
    val sample by produceState(ArtSampler.cached(source ?: "seed:$seed"), source, seed) {
        value = ArtSampler.load(context.applicationContext, source, seed)
    }
    return sample
}
