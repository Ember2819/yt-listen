package dev.ytlisten.download

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import dev.ytlisten.extract.Http
import dev.ytlisten.extract.HttpStatusException
import dev.ytlisten.extract.ResolvedStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.nio.ByteBuffer
import kotlin.coroutines.coroutineContext

/** The files that make up an HLS media playlist's audio, in order (the initialization segment first, if any). */
internal object HlsPlaylist {
    private val MAP_URI = Regex("""[:,]URI="([^"]+)"""")

    /** Reads the playlist [text] found at [url]. Only plain, complete, unencrypted audio is accepted. */
    fun parse(url: String, text: String): List<String> {
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.firstOrNull()?.startsWith("#EXTM3U") != true) throw IOException("Not an HLS playlist")
        val base = URI(url)
        var init: String? = null
        val segments = ArrayList<String>()
        var awaitingSegment = false
        for (line in lines) {
            when {
                line.startsWith("#EXT-X-KEY:") && "METHOD=NONE" !in line -> throw IOException("The stream is encrypted")
                line == "#EXT-X-GAP" || line.startsWith("#EXT-X-SKIP:") -> throw IOException("Incomplete HLS playlist")
                line.startsWith("#EXTINF:") -> {
                    if (awaitingSegment) throw IOException("Missing HLS segment")
                    awaitingSegment = true
                }
                line.startsWith("#EXT-X-STREAM-INF:") || line.startsWith("#EXT-X-BYTERANGE:") || "BYTERANGE=" in line && line.startsWith("#EXT-X-MAP:") ->
                    throw IOException("Unsupported HLS playlist")
                line.startsWith("#EXT-X-MAP:") -> {
                    val map = MAP_URI.find(line)?.let { base.resolve(it.groupValues[1]).toString() } ?: throw IOException("Unsupported HLS playlist")
                    if (init != null && init != map) throw IOException("Unsupported HLS playlist")
                    init = map
                }
                !line.startsWith("#") -> {
                    segments += base.resolve(line).toString()
                    awaitingSegment = false
                }
            }
        }
        if (awaitingSegment) throw IOException("Missing HLS segment")
        if (segments.isEmpty()) throw IOException("The HLS playlist is empty")
        if ("#EXT-X-ENDLIST" !in lines) throw IOException("Live streams can't be saved")
        return listOfNotNull(init) + segments
    }
}

internal fun hlsSegmentDirectory(part: File) = File(part.path + ".hls")

/**
 * Downloads an HLS stream into one audio file. MP3 segments simply follow each other; AAC ones are fragments, which
 * are rewritten into an ordinary MP4 so the file can be seeked and other apps can open it.
 */
internal class HlsDownloader(
    private val parallel: Int = 4,
    private val client: OkHttpClient = Http.downloadClient,
) {

    /** Downloads into [part] from the start, reporting progress 0..1. Returns the number of bytes in it. */
    suspend fun download(stream: ResolvedStream, part: File, meta: File, onProgress: suspend (Float) -> Unit): Long = withContext(Dispatchers.IO) {
        part.parentFile?.mkdirs()
        // The same .part can have a progressive download's resume metadata from an earlier attempt.
        if (meta.exists() && !meta.delete()) throw IOException("Couldn't clear partial download metadata")
        join(stream, part, onProgress)
        if (stream.ext == "m4a") {
            val remuxed = File(part.path + ".m4a")
            try {
                remux(part, remuxed)
                if (!remuxed.renameTo(part)) throw IOException("Couldn't move finished download into place")
            } finally {
                remuxed.delete()
            }
        }
        part.length()
    }

    /** Writes every segment into [out], in order. */
    internal suspend fun join(stream: ResolvedStream, out: File, onProgress: suspend (Float) -> Unit) {
        val spills = hlsSegmentDirectory(out)
        // A process can die before finally runs. Each track reuses the same directory and batch slots.
        if (!spills.deleteRecursively()) throw IOException("Couldn't clear temporary HLS segments")
        // Relative URIs are based on the final playlist address, which can be on a different CDN.
        val (url, playlist) = fetch(stream.url, stream.headers) { response, body ->
            val source = body.source()
            if (body.contentLength() > MAX_PLAYLIST_BYTES || source.request(MAX_PLAYLIST_BYTES + 1)) {
                throw IOException("HLS playlist is too large")
            }
            val bytes = source.readByteArray()
            checkBodySize(body, bytes.size.toLong())
            response.request.url.toString() to bytes.decodeToString()
        }
        val files = HlsPlaylist.parse(url, playlist)
        var done = 0
        try {
            out.outputStream().use { sink ->
                for (batch in files.chunked(parallel)) {
                    val parts = coroutineScope {
                        batch.mapIndexed { slot, segmentUrl ->
                            async {
                                fetch(segmentUrl, stream.headers) { _, body -> readSegment(body, spills, slot) }
                            }
                        }.awaitAll()
                    }
                    for (part in parts) {
                        coroutineContext.ensureActive()
                        when (part) {
                            is Segment.Memory -> sink.write(part.bytes)
                            is Segment.OnDisk -> {
                                part.file.inputStream().use { it.copyToWhileActive(sink) }
                                part.file.delete()
                            }
                        }
                    }
                    done += batch.size
                    onProgress(done.toFloat() / files.size)
                }
            }
        } finally {
            spills.deleteRecursively()
        }
    }

    private sealed interface Segment {
        class Memory(val bytes: ByteArray) : Segment
        class OnDisk(val file: File) : Segment
    }

    private suspend fun readSegment(body: ResponseBody, dir: File, slot: Int): Segment {
        val source = body.source()
        if (body.contentLength() <= IN_MEMORY_SEGMENT_BYTES && !source.request(IN_MEMORY_SEGMENT_BYTES + 1)) {
            val bytes = source.readByteArray()
            checkBodySize(body, bytes.size.toLong())
            return Segment.Memory(bytes)
        }
        if (!dir.mkdir() && !dir.isDirectory) throw IOException("Couldn't create temporary HLS segment directory")
        val file = File(dir, slot.toString())
        try {
            // request() leaves its bytes buffered. Copy them along with the rest of the response.
            val size = file.outputStream().use { source.inputStream().copyToWhileActive(it) }
            checkBodySize(body, size)
            return Segment.OnDisk(file)
        } catch (e: Throwable) {
            file.delete()
            throw e
        }
    }

    private fun checkBodySize(body: ResponseBody, size: Long) {
        if (size == 0L) throw IOException("Empty response body")
        val declaredSize = body.contentLength()
        if (declaredSize >= 0 && size != declaredSize) throw IOException("Incomplete response body")
    }

    private suspend fun InputStream.copyToWhileActive(out: OutputStream): Long {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            coroutineContext.ensureActive()
            val count = read(buffer)
            if (count == -1) return total
            coroutineContext.ensureActive()
            out.write(buffer, 0, count)
            total += count
        }
    }

    private suspend fun <T> fetch(
        url: String,
        headers: Map<String, String>,
        read: suspend (Response, ResponseBody) -> T,
    ): T {
        var delayMs = 1_000L
        for (attempt in 1..ATTEMPTS) {
            try {
                val request = Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
                return client.newCall(request).useDownloadResponse { r ->
                    if (r.code in REJECTED) throw StreamRejectedException(r.code, "HTTP ${r.code}")
                    if (!r.isSuccessful) throw HttpStatusException(r.code, url)
                    // We request whole resources. Appending a partial response would silently drop audio.
                    if (r.code == 206 || r.header("Content-Range") != null) throw IOException("Incomplete HLS response")
                    val body = r.body ?: throw IOException("Empty response body")
                    withContext(Dispatchers.IO) { read(r, body) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                if (e is StreamRejectedException || attempt == ATTEMPTS) throw e
                delay(delayMs)
                delayMs *= 2
            }
        }
        error("unreachable")
    }

    private suspend fun remux(input: File, output: File) {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            extractor.setDataSource(input.path)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IOException("The download has no audio")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val m = MediaMuxer(output.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).also { muxer = it }
            val target = m.addTrack(format)
            m.start()
            val maxSample = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 0
            val buffer = ByteBuffer.allocate(maxOf(maxSample, 256 * 1024))
            val info = MediaCodec.BufferInfo()
            while (true) {
                coroutineContext.ensureActive()
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                info.set(0, size, extractor.sampleTime, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                m.writeSampleData(target, buffer, info)
                extractor.advance()
            }
            m.stop()
        } catch (e: RuntimeException) { // MediaMuxer reports a broken stream as IllegalStateException
            if (e is CancellationException) throw e
            throw IOException("Couldn't save the download as one file", e)
        } finally {
            runCatching { muxer?.release() }
            extractor.release()
        }
    }

    private companion object {
        const val ATTEMPTS = 4
        const val IN_MEMORY_SEGMENT_BYTES = 1024L * 1024
        const val MAX_PLAYLIST_BYTES = 2L * 1024 * 1024
        val REJECTED = setOf(401, 403, 404, 410)
    }
}
