package dev.ytlisten.download

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import dev.ytlisten.core.NavidromeId
import dev.ytlisten.core.SoundCloudId
import dev.ytlisten.core.XId
import dev.ytlisten.data.Storage
import dev.ytlisten.extract.Http
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

internal const val MAX_THUMBNAIL_BYTES = 16L * 1024 * 1024
// Decoders can need scratch space based on source dimensions even when the bitmap is sampled.
private const val MAX_SOURCE_EDGE = 8_192
private const val MAX_SOURCE_PIXELS = 32L * 1024 * 1024
private const val MAX_THUMBNAIL_EDGE = 1_600

/**
 * Caches a video's thumbnail locally so the library and the media notification work offline.
 * Writes the primary image (with detected letterbox bars removed) and the centre square to their storage paths.
 */
object Thumbnails {
    private const val TAG = "Thumbnails"
    private val cacheLocks = TrackDownloadLock()

    /** Returns the primary thumbnail, or null if no candidate could be cached. */
    suspend fun cache(storage: Storage, videoId: String, fallbackUrl: String?): File? =
        cache(storage, videoId, fallbackUrl, session = null)

    internal suspend fun cache(
        storage: Storage,
        videoId: String,
        fallbackUrl: String?,
        session: ServerDownloadSession?,
    ): File? = cache(storage.thumbFile(videoId), storage.squareThumbFile(videoId), videoId, fallbackUrl, session)

    internal suspend fun cache(
        out: File,
        sq: File,
        videoId: String,
        fallbackUrl: String?,
        session: ServerDownloadSession?,
    ): File? = withContext(Dispatchers.IO) {
        val cache = suspend { cacheWithLock(out, sq, videoId, fallbackUrl, session) }
        // Watch the sign-in before waiting for the per-thumbnail lock.
        if (session != null) session.whileCurrent(block = cache) else cache()
    }

    private suspend fun cacheWithLock(
        out: File,
        sq: File,
        videoId: String,
        fallbackUrl: String?,
        session: ServerDownloadSession?,
    ): File? = cacheLocks.withTrack(out.absolutePath) {
        session?.checkCurrent()
        if (out.hasThumbnail() && sq.hasThumbnail()) return@withTrack out
        val youtubeUrls = if (SoundCloudId.isTrack(videoId) || XId.isTrack(videoId) || NavidromeId.isSong(videoId)) emptyList() else listOf(
            "https://i.ytimg.com/vi/$videoId/maxresdefault.jpg",
            "https://i.ytimg.com/vi/$videoId/sddefault.jpg",
            "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
        )
        val source = out.resolveSibling("${out.name}.source.tmp")
        for (url in (youtubeUrls + listOfNotNull(fallbackUrl)).distinct()) {
            try {
                source.parentFile?.mkdirs()
                session?.checkCurrent()
                if (!fetch(url, source)) continue
                // YouTube serves tiny grey placeholders for unavailable thumbnails.
                if (url in youtubeUrls && source.length() <= 2_000) continue
                if (process(source, out, sq, session)) return@withTrack out
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                session?.checkCurrent()
                Log.d(TAG, "Thumbnail for $videoId failed: ${e.javaClass.simpleName}")
            } finally {
                source.delete()
            }
        }
        null
    }

    private suspend fun fetch(url: String, source: File): Boolean {
        val request = Request.Builder().url(url).header("User-Agent", Http.BROWSER_UA).build()
        return Http.client.newCall(request).useDownloadResponse { response ->
            if (!response.isSuccessful) return@useDownloadResponse false
            val body = response.body ?: return@useDownloadResponse false
            source.outputStream().use { output ->
                copyThumbnailBody(body.byteStream(), output, body.contentLength())
            }
        }
    }

    private suspend fun process(source: File, out: File, sq: File, session: ServerDownloadSession?): Boolean {
        val stagedWide = out.resolveSibling("${out.name}.wide.tmp")
        val stagedSquare = out.resolveSibling("${out.name}.square.tmp")
        val context = currentCoroutineContext()
        context.ensureActive()
        session?.checkCurrent()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.path, bounds)
        val sample = thumbnailSampleSize(bounds.outWidth, bounds.outHeight) ?: return false
        context.ensureActive()
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val src = BitmapFactory.decodeFile(source.path, options) ?: return false
        try {
            source.delete()
            if (maxOf(src.width, src.height) > MAX_THUMBNAIL_EDGE) return false
            context.ensureActive()
            // Strip letterbox bars (sddefault/hqdefault are 4:3 with black bars around 16:9 content).
            var cropTop = 0
            var cropH = src.height
            if (bounds.outWidth * 3 == bounds.outHeight * 4 &&
                isDarkBand(src, 0, src.height / 8) && isDarkBand(src, src.height * 7 / 8, src.height)
            ) {
                cropH = (src.width * 9 / 16).coerceIn(1, src.height)
                cropTop = (src.height - cropH) / 2
            }
            writeCrop(src, 0, cropTop, src.width, cropH, stagedWide)
            context.ensureActive()
            val side = minOf(src.width, cropH)
            writeCrop(src, (src.width - side) / 2, cropTop + (cropH - side) / 2, side, side, stagedSquare)
            context.ensureActive()
            session?.checkCurrent()
            publishThumbnailPair(stagedWide, out, stagedSquare, sq)
            return true
        } finally {
            src.recycle()
            stagedWide.delete()
            stagedSquare.delete()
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

    private fun writeCrop(src: Bitmap, x: Int, y: Int, width: Int, height: Int, file: File) {
        val crop = Bitmap.createBitmap(src, x, y, width, height)
        try {
            file.outputStream().use { output ->
                if (!crop.compress(Bitmap.CompressFormat.JPEG, 90, output)) throw IOException("Couldn't encode thumbnail")
            }
        } finally {
            if (crop !== src) crop.recycle()
        }
    }
}

internal fun thumbnailSampleSize(width: Int, height: Int): Int? {
    val longest = maxOf(width, height)
    if (minOf(width, height) <= 0 || longest > MAX_SOURCE_EDGE || width.toLong() * height > MAX_SOURCE_PIXELS) return null
    var sample = 1
    while (longest > MAX_THUMBNAIL_EDGE * sample) sample *= 2
    return sample
}

internal suspend fun copyThumbnailBody(input: InputStream, output: OutputStream, contentLength: Long): Boolean {
    if (contentLength == 0L || contentLength > MAX_THUMBNAIL_BYTES) return false
    val context = currentCoroutineContext()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var total = 0L
    while (true) {
        context.ensureActive()
        // One extra byte distinguishes a complete body at the limit from an oversized one.
        val count = input.read(buffer, 0, minOf(buffer.size.toLong(), MAX_THUMBNAIL_BYTES - total + 1).toInt())
        if (count == -1) return total > 0 && (contentLength < 0 || total == contentLength)
        total += count
        if (total > MAX_THUMBNAIL_BYTES || (contentLength >= 0 && total > contentLength)) return false
        output.write(buffer, 0, count)
    }
}

private fun File.hasThumbnail(): Boolean = isFile && length() > 0

internal fun publishThumbnailPair(stagedWide: File, wide: File, stagedSquare: File, square: File) {
    if (!stagedWide.hasThumbnail() || !stagedSquare.hasThumbnail()) throw IOException("Incomplete thumbnail pair")

    // Publish the missing file last so an interrupted repair still has a cache miss on retry.
    if (wide.hasThumbnail() && !square.hasThumbnail()) {
        Files.move(stagedWide.toPath(), wide.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        Files.move(stagedSquare.toPath(), square.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    } else {
        Files.move(stagedSquare.toPath(), square.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        Files.move(stagedWide.toPath(), wide.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    }
}
