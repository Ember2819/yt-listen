package dev.ytlisten.download

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import dev.ytlisten.extract.Http
import dev.ytlisten.extract.HttpStatusException
import dev.ytlisten.extract.ResolvedStream
import dev.ytlisten.extract.StillLiveException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.BufferedSource
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.SocketTimeoutException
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
        if ("#EXT-X-ENDLIST" !in lines) throw StillLiveException()
        return listOfNotNull(init) + segments
    }

    fun durationSec(text: String): Double =
        text.lineSequence().filter { it.startsWith("#EXTINF:") }.sumOf { it.substring(8).substringBefore(',').trim().toDoubleOrNull() ?: 0.0 }
}

/**
 * Downloads an HLS stream into one audio file. MP3 segments simply follow each other; AAC ones are fragments, which
 * are rewritten into an ordinary MP4 so the file can be seeked and other apps can open it. Segments that carry video
 * too (see [TransportStreamAudio]) are stripped to their AAC as they arrive.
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
        // Relative URIs are based on the final playlist address, which can be on a different CDN.
        val (url, playlist) = fetch(stream.url, stream.headers) { response, body ->
            val source = body.source()
            if (body.contentLength() > MAX_PLAYLIST_BYTES || source.request(MAX_PLAYLIST_BYTES + 1)) {
                throw PermanentFailure("HLS playlist is too large")
            }
            val bytes = source.readByteArray()
            checkBodySize(body, bytes.size.toLong())
            response.request.url.toString() to bytes.decodeToString()
        }
        val files = HlsPlaylist.parse(url, playlist)
        if (stream.mayBePartial && HlsPlaylist.durationSec(playlist) < stream.durationSec * 0.95) {
            throw PermanentFailure("YouTube is still processing this stream. Try again later.")
        }
        RandomAccessFile(out, "rw").use { sink ->
            sink.setLength(0)
            val writer = SegmentWriter(sink, audioOnly = stream.ext == "m4a")
            var done = 0
            for (batch in files.chunked(parallel)) {
                coroutineScope {
                    var tail: Deferred<Unit>? = null
                    for (segment in batch) {
                        val previous = tail
                        tail = async(start = CoroutineStart.UNDISPATCHED) {
                            writer.downloadSegment(segment, stream.headers, previous)
                        }
                    }
                }
                done += batch.size
                onProgress(done.toFloat() / files.size)
            }
        }
    }

    private inner class SegmentWriter(private val sink: RandomAccessFile, private val audioOnly: Boolean) {
        private val buffer = ByteArray(64 * 1024)
        @Volatile private var writing = false

        suspend fun downloadSegment(url: String, headers: Map<String, String>, previous: Deferred<Unit>?) {
            val appended = fetch(url, headers, previous) { _, body ->
                // Start requests in parallel, but let only the next writer read its body. A slow
                // writer can take as long as it needs without discarding the responses behind it.
                if (previous != null) {
                    while (withTimeoutOrNull(ORDER_WAIT_MS) { previous.await() } == null) {
                        // On a serial server this response can hold up the earlier request. Close
                        // it only if there is no active writer and retry in turn.
                        if (!writing && !previous.isCompleted) return@fetch false
                    }
                }
                appendSegment(body)
                true
            }
            if (!appended) {
                previous?.await()
                fetch(url, headers) { _, body -> appendSegment(body) }
            }
        }

        private suspend fun appendSegment(body: ResponseBody) {
            val start = writeFile { sink.filePointer }
            writing = true
            try {
                val source = body.source()
                val video = if (audioOnly && isTransportStream(source)) {
                    TransportStreamAudio { bytes, offset, count -> writeFile { sink.write(bytes, offset, count) } }
                } else null
                var size = if (audioOnly) skipId3(source) else 0L
                val input = source.inputStream()
                while (true) {
                    coroutineContext.ensureActive()
                    val count = input.read(buffer)
                    if (count == -1) break
                    coroutineContext.ensureActive()
                    if (video != null) video.feed(buffer, count) else writeFile { sink.write(buffer, 0, count) }
                    size += count
                }
                checkBodySize(body, size)
                video?.finish()
            } catch (e: Throwable) {
                // A retry must begin after the last complete segment.
                writeFile {
                    sink.setLength(start)
                    sink.seek(start)
                }
                throw e
            } finally {
                writing = false
            }
        }
    }

    /** Two sync bytes a packet apart; nothing else a segment can be starts that way. */
    private fun isTransportStream(source: BufferedSource): Boolean {
        val next = TransportStreamAudio.PACKET.toLong()
        val sync = TransportStreamAudio.SYNC.toByte()
        return source.request(next + 1) && source.buffer[0] == sync && source.buffer[next] == sync
    }

    /**
     * Segments of plain AAC each start with an ID3 tag saying when they play. In the middle of a file it would only
     * be mistaken for damaged audio. Returns the bytes skipped.
     */
    private fun skipId3(source: BufferedSource): Long {
        if (!source.request(10) || source.buffer.snapshot(3).utf8() != "ID3") return 0
        val size = (6L..9L).fold(0L) { total, i -> total shl 7 or (source.buffer[i].toLong() and 0x7f) } + 10
        source.skip(size)
        return size
    }

    private class PermanentFailure(message: String, cause: IOException? = null) : IOException(message, cause)

    private inline fun <T> writeFile(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        // A full disk can't be fixed by requesting the same audio from the server again.
        throw PermanentFailure(e.message ?: "Couldn't write the download", e)
    }

    private fun checkBodySize(body: ResponseBody, size: Long) {
        if (size == 0L) throw IOException("Empty response body")
        val declaredSize = body.contentLength()
        if (declaredSize >= 0 && size != declaredSize) throw IOException("Incomplete response body")
    }

    private suspend fun <T> fetch(
        url: String,
        headers: Map<String, String>,
        previous: Deferred<Unit>? = null,
        read: suspend (Response, ResponseBody) -> T,
    ): T {
        var delayMs = 1_000L
        var failures = 0
        while (true) {
            try {
                val request = Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
                return client.newCall(request).useDownloadResponse { r ->
                    if (r.code in REJECTED) throw StreamRejectedException(r.code, "HTTP ${r.code}")
                    // Only a whole resource can be joined. A 202 response may just describe a pending job.
                    if (r.code != 200) throw HttpStatusException(r.code, url)
                    if (r.header("Content-Range") != null) throw IOException("Incomplete HLS response")
                    val body = r.body ?: throw IOException("Empty response body")
                    withContext(Dispatchers.IO) { read(r, body) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                if (e is StreamRejectedException || e is PermanentFailure) throw e
                // A serial server may be busy sending the previous segment. A speculative
                // request must not exhaust its retries or cancel that working transfer.
                if (e is SocketTimeoutException && previous != null && !previous.isCompleted) {
                    previous.await()
                    continue
                }
                if (++failures == ATTEMPTS) throw e
                delay(delayMs)
                delayMs *= 2
            }
        }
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
        const val ORDER_WAIT_MS = 1_000L
        /** A day-long livestream lists some 40,000 segments, in over 4 MB. */
        const val MAX_PLAYLIST_BYTES = 16L * 1024 * 1024
        val REJECTED = setOf(401, 403, 404, 410)
    }
}
