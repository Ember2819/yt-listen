package dev.ytlisten.playback

import dev.ytlisten.core.AudioSpectrum
import dev.ytlisten.extract.ResolvedStream
import dev.ytlisten.platform.elapsedRealtime
import dev.ytlisten.platform.executable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import kotlin.math.abs
import kotlin.math.roundToInt

internal const val PCM_RATE = 48_000
internal const val PCM_FRAME_BYTES = 4 // signed little-endian stereo 16-bit
private const val CHUNK_FRAMES = PCM_RATE / 50

internal interface DesktopPcmSink : Closeable {
    val playedFrames: Long
    val writableBytes: Int
    fun write(data: ByteArray, offset: Int, size: Int): Int
}

internal class DesktopAudioUnavailable : IOException("Couldn't open the audio output")
internal class DesktopDecoderUnavailable : IOException("Couldn't start FFmpeg")

internal class DesktopJavaSoundSink : DesktopPcmSink {
    private val line = try {
        val format = AudioFormat(PCM_RATE.toFloat(), 16, 2, true, false)
        AudioSystem.getSourceDataLine(format).also {
            try {
                it.open(format, CHUNK_FRAMES * PCM_FRAME_BYTES * 6)
                it.start()
            } catch (e: Exception) {
                it.close()
                throw e
            }
        }
    } catch (_: Exception) {
        throw DesktopAudioUnavailable()
    }

    override val playedFrames get() = line.longFramePosition
    override val writableBytes get() = line.available()
    override fun write(data: ByteArray, offset: Int, size: Int) = line.write(data, offset, size)
    override fun close() {
        line.stop()
        line.flush()
        line.close()
    }
}

internal data class DesktopAudioOptions(val speed: Float, val skipSilence: Boolean, val normalize: Boolean)

internal sealed interface DesktopDecoderInput {
    class Local(val file: File) : DesktopDecoderInput
    class Loopback(val url: String, val hls: Boolean, val live: Boolean = false) : DesktopDecoderInput
}

internal fun desktopFfmpegCommand(
    input: DesktopDecoderInput, positionMs: Long, options: DesktopAudioOptions,
): List<String> = buildList {
    addAll(listOf(executable("ffmpeg"), "-nostdin", "-hide_banner", "-loglevel", "quiet", "-filter_threads", "1"))
    val audioFormats = "aac,ac3,aiff,ape,asf,au,eac3,flac,matroska,webm,mp3,mov,mp4,m4a,mpegts,ogg,wav,wv"
    val url = when (input) {
        is DesktopDecoderInput.Local -> {
            addAll(listOf("-protocol_whitelist", "file", "-format_whitelist", audioFormats))
            "file:${input.file.absolutePath}"
        }
        is DesktopDecoderInput.Loopback -> {
            addAll(listOf("-protocol_whitelist", if (input.hls) "http,tcp,crypto" else "http,tcp"))
            addAll(listOf("-rw_timeout", "20000000", "-format_whitelist", if (input.hls) "hls,$audioFormats" else audioFormats))
            if (input.hls) {
                val extensions = "m3u8,key,ts,aac,ac3,ec3,eac3,mp3,mp4,m4a,m4s,cmfa,fmp4,flac,ogg,oga,wav"
                addAll(listOf("-f", "hls", "-allowed_extensions", extensions))
                // The playlist begins where playback does.
                if (input.live) addAll(listOf("-live_start_index", "0"))
            }
            input.url
        }
    }
    if (positionMs > 0 && (input as? DesktopDecoderInput.Loopback)?.live != true) {
        addAll(listOf("-ss", "${positionMs / 1000}.${(positionMs % 1000).toString().padStart(3, '0')}"))
    }
    addAll(listOf("-threads", "2", "-i", url, "-map", "0:a:0", "-vn", "-sn", "-dn", "-map_metadata", "-1"))
    val filters = buildList {
        if (options.normalize) add("dynaudnorm=f=150:g=7:p=0.85:m=5")
        var speed = options.speed
        // atempo above 2 can discard samples, and below 0.5 it is unsupported.
        while (speed < 0.5f) {
            add("atempo=0.5")
            speed /= 0.5f
        }
        if (speed > 2f) {
            add("atempo=2")
            speed /= 2f
        }
        if (speed != 1f) add("atempo=$speed")
    }
    if (filters.isNotEmpty()) addAll(listOf("-af", filters.joinToString(",")))
    addAll(listOf("-ac", "2", "-ar", PCM_RATE.toString(), "-c:a", "pcm_s16le", "-f", "s16le", "pipe:1"))
}

internal data class DesktopPcmPosition(val playedMs: Long, val positionMs: Long, val bufferedMs: Long, val queued: Boolean)

/** Relates Java Sound frames to the media clock across speed changes and discarded silence. */
internal class DesktopPcmTimeline(private val startMs: Long, private val speed: Float) {
    private data class Segment(val start: Long, var end: Long, val sourceStart: Long)
    private val segments = ArrayDeque<Segment>()
    private var submitted = 0L
    private var decoded = 0L
    private var position = 0L

    fun append(frames: Int) {
        val last = segments.lastOrNull()
        if (last != null && last.sourceStart + (last.end - last.start) == decoded) {
            last.end += frames
        } else {
            segments.addLast(Segment(submitted, submitted + frames, decoded))
        }
        submitted += frames
        decoded += frames
    }

    fun skip(frames: Int) {
        decoded += frames
    }

    fun snapshot(playedFrames: Long): DesktopPcmPosition {
        val played = playedFrames.coerceIn(0, submitted)
        while (segments.firstOrNull()?.let { it.end <= played } == true) {
            val ended = segments.removeFirst()
            position = ended.sourceStart + ended.end - ended.start
        }
        val next = segments.firstOrNull()
        if (next != null && played > next.start) position = next.sourceStart + played - next.start
        if (played == submitted) position = decoded
        return DesktopPcmPosition(
            playedMs = played * 1000L / PCM_RATE,
            positionMs = mediaMs(position),
            bufferedMs = mediaMs(decoded),
            queued = played < submitted,
        )
    }

    fun leadFrames(playedFrames: Long) = (submitted - playedFrames).coerceAtLeast(0)

    private fun mediaMs(frames: Long) = startMs + (frames * 1000.0 / PCM_RATE * speed).toLong()
}

/** Owns the process, input endpoint and device for one continuous decode. */
internal class DesktopPcmRun(
    private val positionMs: Long,
    private val options: DesktopAudioOptions,
    private val gain: () -> Float,
    private val canPlay: () -> Boolean,
    private val outputTimeoutMs: Long = 8_000L,
    private val sinkFactory: () -> DesktopPcmSink = ::DesktopJavaSoundSink,
) : Closeable {
    private val lock = Any()
    private var closed = false
    private var process: Process? = null
    private var stream: DesktopStreamInput? = null
    private var sink: DesktopPcmSink? = null
    private val timeline = DesktopPcmTimeline(positionMs, options.speed)
    private val spectrum = DesktopPcmSpectrum()
    private var lastPosition = timeline.snapshot(0)
    private var quietFrames = 0
    @Volatile var progressAt = elapsedRealtime()
        private set
    @Volatile var networkFailure = false
        private set
    @Volatile var rejected = false
        private set

    fun snapshot(): DesktopPcmPosition = synchronized(lock) { snapshotLocked() }

    private fun snapshotLocked(): DesktopPcmPosition {
        sink?.let { lastPosition = timeline.snapshot(it.playedFrames) }
        return lastPosition
    }

    fun starting() {
        progressAt = elapsedRealtime()
    }

    suspend fun play(file: File?, remote: ResolvedStream?, allowEmpty: Boolean = false, live: DesktopLiveWindow? = null): Boolean {
        var child: Process? = null
        try {
            val input = synchronized(lock) {
                checkActive()
                if (file != null) DesktopDecoderInput.Local(file)
                else {
                    val bridge = DesktopStreamInput(checkNotNull(remote), live)
                    stream = bridge
                    DesktopDecoderInput.Loopback(bridge.url, remote.isHls, live != null)
                }
            }
            child = synchronized(lock) {
                checkActive()
                try {
                    ProcessBuilder(desktopFfmpegCommand(input, positionMs, options))
                        .redirectError(ProcessBuilder.Redirect.DISCARD)
                        .apply {
                            environment().keys.removeIf {
                                it.equals("FFREPORT", ignoreCase = true) || it.endsWith("_PROXY", ignoreCase = true)
                            }
                        }
                        .start()
                        .also { process = it }
                } catch (_: IOException) {
                    throw DesktopDecoderUnavailable()
                }
            }
            child.outputStream.close()
            var decoded = false
            child.inputStream.use { pcm ->
                val block = ByteArray(CHUNK_FRAMES * PCM_FRAME_BYTES)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = pcm.readNBytes(block, 0, block.size)
                    if (count == 0) break
                    progressAt = elapsedRealtime()
                    val frames = count / PCM_FRAME_BYTES
                    if (frames == 0) break
                    decoded = true
                    push(block, frames)
                }
            }
            // Finish queued samples without waiting forever for a disconnected output device.
            var last = snapshot()
            var advanced = elapsedRealtime()
            while (last.queued) {
                delay(8)
                val next = snapshot()
                if (next.playedMs > last.playedMs) advanced = elapsedRealtime()
                else if (elapsedRealtime() - advanced >= outputTimeoutMs) throw DesktopAudioUnavailable()
                last = next
            }
            return child.waitFor(2, TimeUnit.SECONDS) && child.exitValue() == 0 &&
                (decoded || allowEmpty) && synchronized(lock) { stream?.incomplete != true }
        } finally {
            close()
            child?.waitFor(2, TimeUnit.SECONDS)
        }
    }

    private suspend fun push(block: ByteArray, frames: Int) {
        if (options.skipSilence && isQuiet(block, frames)) {
            quietFrames = (quietFrames + frames).coerceAtMost(PCM_RATE)
            if (quietFrames > PCM_RATE / 8) {
                synchronized(lock) {
                    checkActive()
                    timeline.skip(frames)
                    if (sink == null) lastPosition = timeline.snapshot(0)
                }
                return
            }
        } else {
            quietFrames = 0
        }
        val size = frames * PCM_FRAME_BYTES
        val analysis = if (AudioSpectrum.listening) block.copyOf(size) else null
        applyDesktopGain(block, size, gain())
        var offset = 0
        var writableAt = elapsedRealtime()
        while (offset < size) {
            currentCoroutineContext().ensureActive()
            val written = synchronized(lock) {
                checkActive()
                val out = sink ?: sinkFactory().also { sink = it }
                val available = minOf(out.writableBytes, size - offset) / PCM_FRAME_BYTES * PCM_FRAME_BYTES
                if (available <= 0) return@synchronized 0
                val lead = timeline.leadFrames(out.playedFrames)
                val stamp = System.nanoTime() + lead * 1_000_000_000L / PCM_RATE
                val bytes = out.write(block, offset, available)
                timeline.append(bytes / PCM_FRAME_BYTES)
                spectrum.push(analysis, offset, bytes, stamp)
                bytes
            }
            offset += written
            if (written > 0) writableAt = elapsedRealtime()
            else {
                if (elapsedRealtime() - writableAt >= outputTimeoutMs) throw DesktopAudioUnavailable()
                delay(8)
            }
        }
    }

    private fun checkActive() {
        if (closed || !canPlay()) throw CancellationException("Playback stopped")
    }

    override fun close() {
        val resources = synchronized(lock) {
            if (closed) return
            closed = true
            snapshotLocked()
            val result = Triple(process, stream, sink)
            result.second?.let {
                networkFailure = it.networkFailure
                rejected = it.rejected
            }
            sink = null
            stream = null
            process = null
            result
        }
        // Flush the device before tearing down the endpoint, including on server account changes.
        runCatching { resources.third?.close() }
        resources.first?.destroyForcibly()
        resources.second?.close()
    }
}

private fun isQuiet(block: ByteArray, frames: Int): Boolean {
    for (i in 0 until frames * PCM_FRAME_BYTES step 2) {
        if (abs(littleEndianSample(block, i)) > 104) return false // about -50 dBFS
    }
    return true
}

private fun littleEndianSample(data: ByteArray, offset: Int) =
    (data[offset].toInt() and 0xff) or (data[offset + 1].toInt() shl 8)

internal fun applyDesktopGain(data: ByteArray, size: Int, gain: Float) {
    if (gain == 1f) return
    for (offset in 0 until size step 2) {
        val sample = (littleEndianSample(data, offset) * gain).roundToInt()
        data[offset] = sample.toByte()
        data[offset + 1] = (sample shr 8).toByte()
    }
}

internal class DesktopPcmSpectrum {
    private val spectrum = PcmSpectrum().apply { reset(PCM_RATE) }
    private val mono = FloatArray(PcmSpectrum.WINDOW_SIZE)
    private var filled = 0
    private var heardAt = 0L

    fun push(data: ByteArray?, start: Int, size: Int, stamp: Long) {
        if (data == null || !AudioSpectrum.listening) {
            filled = 0
            return
        }
        for (offset in start until start + size step PCM_FRAME_BYTES) {
            if (filled == 0) heardAt = stamp + (offset - start) / PCM_FRAME_BYTES * 1_000_000_000L / PCM_RATE
            mono[filled++] = (littleEndianSample(data, offset) + littleEndianSample(data, offset + 2)) / 65536f
            if (filled == mono.size) {
                AudioSpectrum.publish(spectrum.analyze(mono), heardAt)
                filled = 0
            }
        }
    }
}
