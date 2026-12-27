package dev.ytlisten.download

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import dev.ytlisten.core.SoundCloudId
import dev.ytlisten.core.NavidromeId
import dev.ytlisten.data.Storage
import dev.ytlisten.extract.Http
import dev.ytlisten.extract.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream

/**
 * Caches a video's thumbnail locally so the library and the media notification work offline.
 * Writes `<id>.jpg` (16:9, letterbox removed) and `<id>_sq.jpg` (centre square, for notification/lockscreen artwork).
 */
object Thumbnails {
    private const val TAG = "Thumbnails"

    /** Returns the 16:9 file, or null if nothing could be fetched. */
    suspend fun cache(storage: Storage, videoId: String, fallbackUrl: String?): File? {
        val out = storage.thumbFile(videoId)
        val sq = storage.squareThumbFile(videoId)
        if (out.exists() && sq.exists()) return out
        val candidates = if (SoundCloudId.isTrack(videoId) || NavidromeId.isSong(videoId)) listOfNotNull(fallbackUrl) else listOfNotNull(
            "https://i.ytimg.com/vi/$videoId/maxresdefault.jpg",
            "https://i.ytimg.com/vi/$videoId/sddefault.jpg",
            "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
            fallbackUrl,
        ).distinct()
        for (url in candidates) {
            try {
                val bytes = fetch(url) ?: continue
                val ok = withContext(Dispatchers.Default) { process(bytes, out, sq) }
                if (ok) return out
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.d(TAG, "Thumbnail for $videoId failed: ${e.javaClass.simpleName}")
            }
        }
        return null
    }

    private suspend fun fetch(url: String): ByteArray? {
        val resp = Http.client.newCall(Request.Builder().url(url).header("User-Agent", Http.BROWSER_UA).build()).await()
        return resp.use { r ->
            if (!r.isSuccessful) return null
            withContext(Dispatchers.IO) { r.body?.bytes() }
        }?.takeIf { it.size > 2_000 } // YouTube serves a tiny grey placeholder for missing maxres
    }

    private fun process(bytes: ByteArray, out: File, sq: File): Boolean {
        val src = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return false
        try {
            // Strip letterbox bars (sddefault/hqdefault are 4:3 with black bars around 16:9 content).
            var cropTop = 0
            var cropH = src.height
            if (src.width * 3 == src.height * 4 && isDarkBand(src, 0, src.height / 8) && isDarkBand(src, src.height * 7 / 8, src.height)) {
                cropH = src.width * 9 / 16
                cropTop = (src.height - cropH) / 2
            }
            val wide = Bitmap.createBitmap(src, 0, cropTop, src.width, cropH)
            val side = minOf(wide.width, wide.height)
            val square = Bitmap.createBitmap(wide, (wide.width - side) / 2, (wide.height - side) / 2, side, side)
            out.parentFile?.mkdirs()
            writeAtomic(wide, out)
            writeAtomic(square, sq)
            if (wide !== src) wide.recycle()
            if (square !== wide) square.recycle()
            return true
        } finally {
            src.recycle()
        }
    }

    private fun isDarkBand(b: Bitmap, fromY: Int, toY: Int): Boolean {
        var sum = 0L
        var n = 0
        val stepX = (b.width / 24).coerceAtLeast(1)
        val stepY = ((toY - fromY) / 6).coerceAtLeast(1)
        var y = fromY
        while (y < toY) {
            var x = 0
            while (x < b.width) {
                val c = b.getPixel(x, y)
                sum += ((c shr 16) and 0xff) + ((c shr 8) and 0xff) + (c and 0xff)
                n += 3
                x += stepX
            }
            y += stepY
        }
        return n > 0 && sum / n < 18
    }

    private fun writeAtomic(bmp: Bitmap, file: File) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        FileOutputStream(tmp).use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }
}
