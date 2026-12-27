package dev.ytlisten.download

import dev.ytlisten.extract.Http
import dev.ytlisten.extract.HttpStatusException
import dev.ytlisten.extract.ResolvedStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.coroutines.coroutineContext

/** The stream URL was rejected (expired / IP-bound / blocked): re-resolve with another backend. */
class StreamRejectedException(val code: Int, message: String) : IOException(message)

@Serializable
private data class PartMeta(val ext: String, val contentLength: Long, val source: String, val legacyOrigin: String? = null)

/**
 * Downloads [ResolvedStream]s in ranged chunks (YouTube throttles large unranged requests), resuming from a
 * `.part` file, with per-chunk retries and exponential backoff.
 */
internal class ChunkedDownloader(private val chunkSize: Long = 4L * 1024 * 1024) {

    /**
     * Downloads into [part] (resuming if [meta] matches this stream), reporting progress 0..1.
     * Returns the number of bytes in the completed part file.
     */
    suspend fun download(
        stream: ResolvedStream,
        part: File,
        meta: File,
        legacyOrigin: String? = null,
        serverSession: ServerDownloadSession? = null,
        onProgress: suspend (Float) -> Unit,
    ): Long =
        withContext(Dispatchers.IO) {
            serverSession?.checkCurrent()
            part.parentFile?.mkdirs()
            // Legacy IDs need a separate account binding in addition to the stream's format and size.
            val previous = runCatching { Http.json.decodeFromString(PartMeta.serializer(), meta.readText()) }.getOrNull()
            val sameStream = previous != null && previous.source == stream.source && previous.ext == stream.ext &&
                stream.contentLength > 0 && previous.contentLength == stream.contentLength && previous.legacyOrigin == legacyOrigin
            if (!sameStream) {
                if (part.exists() && !part.delete()) throw IOException("Couldn't discard the previous partial download")
                val current = PartMeta(stream.ext, stream.contentLength, stream.source, legacyOrigin)
                meta.writeText(Http.json.encodeToString(PartMeta.serializer(), current))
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
                        fetchRange(stream, googlevideo && total > 0, offset, end, total, raf, serverSession) { p, serverTotal ->
                            val size = if (total > 0) total else serverTotal
                            if (size > 0) onProgress(((offset + p).toFloat() / size).coerceIn(0f, 1f))
                        }
                    }
                    if (learnedTotal > 0 && total <= 0) total = learnedTotal
                    offset += written
                    onProgress(if (total > 0) (offset.toFloat() / total).coerceIn(0f, 1f) else 0f)
                    if (eof) break
                }
                if (total > 0 && offset != total) throw IOException("Unexpected download size ($offset of $total bytes)")
                offset
            }
        }

    private data class ChunkResult(val written: Long, val totalFromServer: Long, val eof: Boolean)

    private data class ResponseRange(val length: Long, val total: Long)

    /** A server can cap each chunk, even when it doesn't know the complete size. */
    private fun responseRange(header: String?, start: Long, end: Long): ResponseRange {
        val match = CONTENT_RANGE.matchEntire(header.orEmpty().trim())
            ?: throw StreamRejectedException(206, "Missing or invalid response range")
        val (first, last, size) = match.destructured
        val until = last.toLongOrNull()
        val total = if (size == "*") -1L else size.toLongOrNull()
        if (first.toLongOrNull() != start || until == null || until !in start..end ||
            total == null || (total >= 0 && until >= total)
        ) throw StreamRejectedException(206, "Unexpected response range")
        return ResponseRange(until - start + 1, total)
    }

    /**
     * Fetches bytes [start, end] and writes them at [start] in [raf]. A server that ignores ranges (a live transcode,
     * for one) sends the whole file instead, which is then kept to its end rather than fetched again for every chunk.
     */
    private suspend fun fetchRange(
        stream: ResolvedStream,
        useRangeParam: Boolean,
        start: Long,
        end: Long,
        total: Long,
        raf: RandomAccessFile,
        serverSession: ServerDownloadSession?,
        onChunkProgress: suspend (written: Long, totalFromServer: Long) -> Unit,
    ): ChunkResult {
        val url = if (useRangeParam) stream.url + (if ('?' in stream.url) "&" else "?") + "range=$start-$end" else stream.url
        val builder = Request.Builder().url(url)
        stream.headers.forEach { (k, v) -> builder.header(k, v) }
        if (stream.headers.keys.none { it.equals("User-Agent", true) }) builder.header("User-Agent", Http.BROWSER_UA)
        if (!useRangeParam) builder.header("Range", "bytes=$start-$end")
        val call = Http.downloadClient.newCall(builder.build())
        val readResponse: suspend (Response) -> ChunkResult = read@{ r ->
            when (r.code) {
                401, 403, 404, 410 -> throw StreamRejectedException(r.code, "HTTP ${r.code}")
                416 -> {
                    val contentRange = r.headers("Content-Range").singleOrNull()
                    val size = contentRange?.let { UNSATISFIED_CONTENT_RANGE.matchEntire(it) }
                        ?.groupValues?.get(1)?.toLongOrNull()
                    if (start == 0L || size != start || (total >= 0 && total != start)) {
                        throw StreamRejectedException(416, "Unexpected end of stream")
                    }
                    return@read ChunkResult(0, start, true)
                }
            }
            // A 202 status message would advance an unknown-length transfer without ever reaching EOF.
            if (r.code != 200 && r.code != 206) throw HttpStatusException(r.code, stream.url)
            val body = r.body ?: throw IOException("Empty response body")
            // A whole-file response must match the saved prefix before we append or accept EOF.
            val whole = !useRangeParam && r.code == 200
            val prefixLength = if (whole) start else 0L
            val range = if (r.code == 206) responseRange(r.headers("Content-Range").singleOrNull(), start, end) else null
            val totalFromServer = range?.total ?: if (whole) body.contentLength() else -1L
            if (whole && (r.header("Content-Range") != null || totalFromServer in 0L until start)) {
                throw StreamRejectedException(r.code, "Unexpected whole-file response")
            }
            if (total > 0 && totalFromServer > 0 && totalFromServer != total) {
                throw StreamRejectedException(r.code, "Stream size changed during download")
            }
            val expected = range?.length ?: if (whole) Long.MAX_VALUE else end - start + 1
            val declared = body.contentLength()
            if (declared > expected || (range != null && declared >= 0 && declared != expected)) {
                throw StreamRejectedException(r.code, "Response length does not match the requested range")
            }
            var written = 0L
            val buf = ByteArray(64 * 1024)
            // A retried chunk replaces any partial bytes from the failed attempt.
            raf.setLength(start)
            raf.seek(start - prefixLength)
            body.byteStream().use { input ->
                if (prefixLength > 0) {
                    val saved = ByteArray(buf.size)
                    var remaining = prefixLength
                    while (remaining > 0) {
                        coroutineContext.ensureActive()
                        serverSession?.checkCurrent()
                        val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                        if (n < 0) throw IOException("Stream ended early")
                        raf.readFully(saved, 0, n)
                        for (i in 0 until n) {
                            if (buf[i] != saved[i]) {
                                throw StreamRejectedException(r.code, "Whole-file response does not match saved bytes")
                            }
                        }
                        remaining -= n
                    }
                }
                var lastReport = 0L
                while (written < expected) {
                    coroutineContext.ensureActive()
                    serverSession?.checkCurrent()
                    val n = input.read(buf, 0, minOf(buf.size.toLong(), expected - written).toInt())
                    serverSession?.checkCurrent()
                    if (n < 0) break
                    // A close-delimited or chunked response has no length to compare above. Check its
                    // end before appending the last bytes, or a retry could trust a corrupt complete part.
                    if (!whole && declared < 0 && written + n == expected && input.read() != -1) {
                        raf.setLength(start)
                        throw StreamRejectedException(r.code, "Response exceeds the requested range")
                    }
                    raf.write(buf, 0, n)
                    written += n
                    if (written - lastReport > 256 * 1024) { lastReport = written; onChunkProgress(written, totalFromServer) }
                }
            }
            if (whole && totalFromServer >= 0 && written != totalFromServer - start) {
                throw IOException("Incomplete whole-file response")
            }
            val confirmedEof = whole && start > 0 && totalFromServer == start
            if (written == 0L && !confirmedEof) throw IOException("Server returned no data")
            if (range != null && written != expected) throw IOException("Incomplete response range")
            ChunkResult(written, totalFromServer, whole)
        }
        return if (serverSession != null) {
            serverSession.whileCurrent(onChange = call::cancel) { call.useDownloadResponse(readResponse) }
        } else {
            call.useDownloadResponse(readResponse)
        }
    }

    private companion object {
        val CONTENT_RANGE = Regex("""bytes +(\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE)
        val UNSATISFIED_CONTENT_RANGE = Regex("""bytes \*/(\d+)""", RegexOption.IGNORE_CASE)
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
