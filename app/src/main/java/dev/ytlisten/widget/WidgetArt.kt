package dev.ytlisten.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.util.Log
import androidx.core.graphics.createBitmap
import androidx.palette.graphics.Palette
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import dev.ytlisten.data.Engine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A widget-sized copy of a track's artwork and the colour found in it. */
internal class WidgetArtwork(val key: String, val bitmap: Bitmap, val hue: Int?)

internal object WidgetArtLoader {
    /**
     * Android 12+ cuts the artwork to shape itself (clipToOutline), so it gets a square copy, big enough to fill
     * the 2x2 poster. Older versions get one with its corners already rounded, sized for the 80 dp cover.
     */
    private val clipsItself = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val SIZE = if (clipsItself) 320 else 224
    private const val RADIUS_FRACTION = 0.16f
    private const val TAG = "ListenWidget"

    /** Loads [track]'s artwork: the offline square thumbnail when there is one, else the player's artwork. */
    suspend fun load(context: Context, track: WidgetTrack): WidgetArtwork? = withContext(Dispatchers.IO) {
        try {
            val square = Engine.get(context).storage.squareThumbFile(track.mediaId)
            // Older widget and library records may contain a signed server URL. Use only
            // the cached square for those songs, even before startup maintenance finishes.
            val data: Any = if (square.isFile) square
            else track.storedArtworkUri?.takeIf { it.isNotBlank() } ?: return@withContext null
            val request = ImageRequest.Builder(context)
                .data(data)
                .size(SIZE)
                .allowHardware(false)
                .build()
            val result = SingletonImageLoader.get(context).execute(request) as? SuccessResult
                ?: return@withContext null
            val letterboxed = data is String && WidgetModel.isLetterboxed(data)
            val bitmap = squared(result.image.toBitmap(), letterboxed)
            WidgetArtwork(track.artKey, bitmap, hueOf(bitmap))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't load widget artwork for ${track.mediaId}: ${e.javaClass.simpleName}")
            null
        }
    }

    fun hueOf(bitmap: Bitmap): Int? = runCatching {
        val palette = Palette.from(bitmap).maximumColorCount(16).generate()
        (palette.vibrantSwatch ?: palette.mutedSwatch ?: palette.darkMutedSwatch ?: palette.dominantSwatch)?.rgb
    }.getOrNull()

    /** A [SIZE] square cut from the middle of [source] (rounded below Android 12). */
    private fun squared(source: Bitmap, letterboxed: Boolean): Bitmap {
        val src = if (source.config == Bitmap.Config.HARDWARE) source.copy(Bitmap.Config.ARGB_8888, false) else source
        val (left, top, side) = WidgetModel.squareCrop(src.width, src.height, letterboxed).let { Triple(it[0], it[1], it[2]) }
        val out = createBitmap(SIZE, SIZE)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val bounds = RectF(0f, 0f, SIZE.toFloat(), SIZE.toFloat())
        if (!clipsItself) {
            val radius = SIZE * RADIUS_FRACTION
            canvas.drawRoundRect(bounds, radius, radius, paint)
            paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        }
        canvas.drawBitmap(src, Rect(left, top, left + side, top + side), bounds, paint)
        return out
    }
}
