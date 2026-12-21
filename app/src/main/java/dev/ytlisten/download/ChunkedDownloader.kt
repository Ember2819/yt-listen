package dev.ytlisten.download

import dev.ytlisten.extract.Http
import dev.ytlisten.extract.HttpStatusException
import dev.ytlisten.extract.ResolvedStream
import dev.ytlisten.extract.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.coroutines.coroutineContext

/** The stream URL was rejected (expired / IP-bound / blocked): re-resolve with another backend. */
class StreamRejectedException(val code: Int, message: String) : IOException(message)

@Serializable
private data class PartMeta(val ext: String, val contentLength: Long, val source: String)

/**
 * Downloads [ResolvedStream]s in ranged chunks (YouTube throttles large unranged requests), resuming from a
 * `.part` file, with per-chunk retries and exponential backoff.
 */
class ChunkedDownloader(private val chunkSize: Long = 4L * 1024 * 1024) {

    /**
     * Downloads into [part] (resuming if [meta] matches this stream), reporting progress 0..1.
     * Returns the number of bytes in the completed part file.
     */
    suspend fun download(stream: ResolvedStream, part: File, meta: File, onProgress: suspend (Float) -> Unit): Long =
        withContext(Dispatchers.IO) {
            part.parentFile?.mkdirs()
            // Resume only when the partial file came from an identical stream (same format & size).
            val previous = runCatching { Http.json.decodeFromString(PartMeta.serializer(), meta.readText()) }.getOrNull()
            val sameStream = previous != null && previous.ext == stream.ext && stream.contentLength > 0 && previous.contentLength == stream.contentLength
            if (!sameStream) {
                part.delete()
                meta.writeText(Http.json.encodeToString(PartMeta.serializer(), PartMeta(stream.ext, stream.contentLength, stream.source)))
            }

            var total = stream.contentLength
            RandomAccessFile(part, "rw").use { raf ->
                var offset = raf.length()
                if (total in 1..offset) {
                    if (offset > total) { raf.setLength(0); offset = 0 } else return@withContext offset
                }
                raf.seek(offset)
                val googlevideo = runCatching { java.net.URI(stream.url).host }.getOrNull()?.endsWith("googlevideo.com") == true
                while (total <= 0 || offset < total) {
                    coroutineContext.ensureActive()
                    val end = if (total > 0) minOf(offset + chunkSize, total) - 1 else offset + chunkSize - 1
                    val (written, learnedTotal, eof) = retrying {
                        fetchRange(stream, googlevideo && total > 0, offset, end, raf) { p, serverTotal ->
                            val size = if (total > 0) total else serverTotal
                            if (size > 0) onProgress(((offset + p).toFloat() / size).coerceIn(0f, 1f))
                        }
                    }
                    if (learnedTotal > 0 && total <= 0) total = learnedTotal
                    offset += written
                    onProgress(if (total > 0) (offset.toFloat() / total).coerceIn(0f, 1f) else 0f)
                    // A short chunk only marks the end when the size isn't known; otherwise ask for the rest.
                    if (written == 0L || (eof && total <= 0)) break
                }
                if (total > 0 && offset < total) throw IOException("Download incomplete ($offset of $total bytes)")
                offset
            }
        }

    private data class ChunkResult(val written: Long, val totalFromServer: Long, val eof: Boolean)

    /**
     * Fetches bytes [start, end] and writes them at [start] in [raf]. A server that ignores ranges (a live transcode,
     * for one) sends the whole file instead, which is then kept to its end rather than fetched again for every chunk.
     */
    private suspend fun fetchRange(
        stream: ResolvedStream,
        useRangeParam: Boolean,
        start: Long,
        end: Long,
        raf: RandomAccessFile,
        onChunkProgress: suspend (written: Long, totalFromServer: Long) -> Unit,
    ): ChunkResult {
        val url = if (useRangeParam) stream.url + (if ('?' in stream.url) "&" else "?") + "range=$start-$end" else stream.url
        val builder = Request.Builder().url(url)
        stream.headers.forEach { (k, v) -> builder.header(k, v) }
        if (stream.headers.keys.none { it.equals("User-Agent", true) }) builder.header("User-Agent", Http.BROWSER_UA)
        if (!useRangeParam) builder.header("Range", "bytes=$start-$end")
        val resp = Http.downloadClient.newCall(builder.build()).await()
        resp.use { r ->
            when (r.code) {
                401, 403, 404, 410 -> throw StreamRejectedException(r.code, "HTTP ${r.code}")
                416 -> return ChunkResult(0, -1, true) // range beyond end: we're done
            }
            if (!r.isSuccessful) throw HttpStatusException(r.code, stream.url)
            val body = r.body ?: throw IOException("Empty response body")
            // Server ignored our Range header and is sending the whole file: skip what we already have.
            val whole = !useRangeParam && r.code == 200
            val skip = if (whole) start else 0L
            val totalFromServer = r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                ?: if (whole) body.contentLength() else -1L
            val expected = if (whole) Long.MAX_VALUE else end - start + 1
            var written = 0L
            val buf = ByteArray(64 * 1024)
            // A retried chunk replaces any partial bytes from the failed attempt.
            raf.setLength(start)
            raf.seek(start)
            body.byteStream().use { input ->
                var toSkip = skip
                while (toSkip > 0) {
                    coroutineContext.ensureActive()
                    val n = input.read(buf, 0, minOf(buf.size.toLong(), toSkip).toInt())
                    if (n < 0) throw IOException("Stream ended early")
                    toSkip -= n
                }
                var lastReport = 0L
                while (written < expected) {
                    coroutineContext.ensureActive()
                    val n = input.read(buf, 0, minOf(buf.size.toLong(), expected - written).toInt())
                    if (n < 0) break
                    raf.write(buf, 0, n)
                    written += n
                    if (written - lastReport > 256 * 1024) { lastReport = written; onChunkProgress(written, totalFromServer) }
                }
            }
            if (written == 0L && expected > 0) throw IOException("Server returned no data")
            val eof = written < expected
            return ChunkResult(written, totalFromServer, eof)
        }
    }

    private suspend fun <T> retrying(attempts: Int = 4, block: suspend () -> T): T {
        var delayMs = 1_000L
        var last: Throwable? = null
        repeat(attempts) { i ->
            try {
                return block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: StreamRejectedException) {
                throw e // retrying the same URL won't help
            } catch (e: IOException) {
                last = e
                if (i < attempts - 1) { delay(delayMs); delayMs *= 2 }
            }
        }
        throw last ?: IOException("Download failed")
    }
}
