package dev.ytlisten.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import dev.ytlisten.core.AudioSpectrum
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max

/**
 * Listens to decoded PCM on its way to the audio sink (inside a [TeeAudioProcessor], on the
 * playback thread, after silence skipping and before the speed change) and publishes
 * [AudioSpectrum] levels.
 *
 * Audio reaches this point ahead of the speaker by however much the sink has buffered, so each
 * analysis frame is stamped with when it will be heard:
 *  - while playing, on a virtual clock that advances by the audio's own duration (scaled by
 *    playback speed) and never falls behind the wall clock, which absorbs the burst that fills
 *    the buffer;
 *  - while not playing (preroll after a seek or track change, or audio queued at a pause), frames
 *    are held with their offset into the queue and stamped from the moment playback starts.
 * The clock is owned under [lock]; the main thread only reports play/pause.
 */
@OptIn(UnstableApi::class)
class SpectrumTap : TeeAudioProcessor.AudioBufferSink {
    private val spectrum = PcmSpectrum()
    private val mono = FloatArray(PcmSpectrum.WINDOW_SIZE)

    private var sampleRate = 0
    private var channels = 0
    private var encoding = C.ENCODING_INVALID
    private var filled = 0

    private val lock = Any()
    private var playing = false

    /** While playing: when the next frame will be heard. */
    private var heardAt = 0L

    /** While not playing: how long after playback starts the next frame will be heard. */
    private var lead = 0L

    /** Frames analysed while not playing, waiting for a start time. */
    private val pending = ArrayDeque<Held>()

    private class Held(val bands: FloatArray, val offset: Long)

    /** Playback speed, set from the player thread. */
    @Volatile var speed: Float = 1f

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) = synchronized(lock) {
        sampleRate = sampleRateHz
        channels = channelCount
        this.encoding = encoding
        filled = 0
        heardAt = 0L
        lead = 0L
        pending.clear()
        spectrum.reset(sampleRateHz)
        AudioSpectrum.clear()
    }

    /** Called by the service (main thread) when playback starts or stops. */
    fun onPlayingChanged(isPlaying: Boolean) = synchronized(lock) {
        val now = System.nanoTime()
        if (isPlaying == playing) return@synchronized
        playing = isPlaying
        if (isPlaying) {
            // Everything queued while stopped plays out from now, in order.
            for (held in pending) AudioSpectrum.publish(held.bands, now + held.offset)
            pending.clear()
            heardAt = now + lead
            lead = 0L
        } else {
            // What is still buffered is heard after the next start.
            lead = (heardAt - now).coerceIn(0L, 1_000_000_000L)
        }
    }

    override fun handleBuffer(buffer: ByteBuffer) {
        if (sampleRate <= 0 || channels <= 0) return
        val bytesPerSample = when (encoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_FLOAT -> 4
            else -> return
        }
        val frameBytes = bytesPerSample * channels
        if (!AudioSpectrum.listening) {
            // Preserve the sink clock for reopening mid-song without reading or mixing any samples.
            val frames = filled + buffer.remaining() / frameBytes
            filled = 0
            synchronized(lock) {
                pending.clear()
                val duration = durationNs(frames)
                if (playing) heardAt = max(heardAt, System.nanoTime()) + duration else lead += duration
            }
            return
        }
        val data = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        var position = data.position()
        val end = data.limit() - frameBytes + 1
        while (position < end) {
            var sum = 0f
            for (c in 0 until channels) {
                val at = position + c * bytesPerSample
                sum += if (bytesPerSample == 2) data.getShort(at) / 32768f else data.getFloat(at)
            }
            mono[filled++] = sum / channels
            position += frameBytes
            if (filled == mono.size) {
                filled = 0
                frame()
            }
        }
    }

    private fun durationNs(frames: Int) =
        (frames * 1_000_000_000L / sampleRate / speed.coerceIn(0.1f, 8f)).toLong()

    private fun frame() = synchronized(lock) {
        val duration = durationNs(mono.size)
        val stamp: Long
        val offset: Long
        if (playing) {
            val now = System.nanoTime()
            if (heardAt < now) heardAt = now
            stamp = heardAt
            offset = 0L
            heardAt += duration
        } else {
            stamp = 0L
            offset = lead
            lead += duration
        }
        val bands = spectrum.analyze(mono)

        if (playing) {
            AudioSpectrum.publish(bands, stamp)
        } else {
            if (pending.size >= MAX_HELD) pending.removeFirst()
            pending.addLast(Held(bands.copyOf(), offset))
        }
    }

    private companion object {
        /** About three seconds of frames: more than any sink buffers. */
        const val MAX_HELD = 140
    }
}

/**
 * The sink's processing chain with the spectrum tap placed after silence skipping (so trimmed
 * gaps never reach the clock) and before Sonic (so the clock divides by speed itself).
 * Float output and offload bypass processors entirely, which would leave the visualizer silent;
 * the app uses neither.
 */
@OptIn(UnstableApi::class)
class TappedProcessorChain(tap: TeeAudioProcessor) : androidx.media3.common.audio.AudioProcessorChain {
    private val silence = androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor()
    private val sonic = androidx.media3.common.audio.SonicAudioProcessor()
    private val base = androidx.media3.exoplayer.audio.DefaultAudioSink.DefaultAudioProcessorChain(emptyArray(), silence, sonic)
    private val processors = arrayOf<androidx.media3.common.audio.AudioProcessor>(silence, tap, sonic)

    override fun getAudioProcessors(): Array<androidx.media3.common.audio.AudioProcessor> = processors
    override fun applyPlaybackParameters(playbackParameters: androidx.media3.common.PlaybackParameters) =
        base.applyPlaybackParameters(playbackParameters)
    override fun applySkipSilenceEnabled(skipSilenceEnabled: Boolean) = base.applySkipSilenceEnabled(skipSilenceEnabled)
    override fun getMediaDuration(playoutDuration: Long) = base.getMediaDuration(playoutDuration)
    override fun getSkippedOutputFrameCount() = base.getSkippedOutputFrameCount()
}
