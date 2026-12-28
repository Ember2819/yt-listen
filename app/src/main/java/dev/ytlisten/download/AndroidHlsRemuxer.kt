package dev.ytlisten.download

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.coroutines.coroutineContext

internal suspend fun remuxHlsAudio(input: File, output: File) {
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
