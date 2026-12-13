package dev.ytlisten.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import dev.ytlisten.core.AudioSpectrum
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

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
    private val n = 1024
    private val half = n / 2
    private val window = FloatArray(n) { (0.5 - 0.5 * cos(2 * PI * it / (n - 1))).toFloat() }
    private val cosTable = FloatArray(half) { cos(2 * PI * it / n).toFloat() }
    private val sinTable = FloatArray(half) { sin(2 * PI * it / n).toFloat() }
    private val reversed = IntArray(n).also { table ->
        val bits = Integer.numberOfTrailingZeros(n)
        for (i in 0 until n) table[i] = Integer.reverse(i) ushr (32 - bits)
    }
    private val mono = FloatArray(n)
    private val re = FloatArray(n)
    private val im = FloatArray(n)
    private val bands = FloatArray(AudioSpectrum.BANDS)
    private val peaks = FloatArray(AudioSpectrum.BANDS) { -30f }
    private var edges = IntArray(AudioSpectrum.BANDS + 1)

    private var sampleRate = 0
    private var channels = 0
    private var encoding = C.ENCODING_INVALID
    private var filled = 0

    private var lowAverage = 0f

    /** Audio time analysed since the last flush; spaces beats regardless of when they are heard. */
    private var audioNs = 0L
    private var lastBeatAudioNs = Long.MIN_VALUE / 2

    private val lock = Any()
    private var playing = false

    /** While playing: when the next frame will be heard. */
    private var heardAt = 0L

    /** While not playing: how long after playback starts the next frame will be heard. */
    private var lead = 0L

    /** Frames analysed while not playing, waiting for a start time. */
    private val pending = ArrayDeque<Held>()

    private class Held(val bands: FloatArray, val beat: Boolean, val offset: Long)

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
        lowAverage = 0f
        audioNs = 0L
        lastBeatAudioNs = Long.MIN_VALUE / 2
        edges = bandEdges(sampleRateHz)
        AudioSpectrum.clear()
    }

    /** Called by the service (main thread) when playback starts or stops. */
    fun onPlayingChanged(isPlaying: Boolean) = synchronized(lock) {
        val now = System.nanoTime()
        if (isPlaying == playing) return@synchronized
        playing = isPlaying
        if (isPlaying) {
            // Everything queued while stopped plays out from now, in order.
            for (held in pending) AudioSpectrum.publish(held.bands, held.beat, now + held.offset)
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
        val data = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val frameBytes = bytesPerSample * channels
        var position = data.position()
        val end = data.limit() - frameBytes + 1
        val analyse = AudioSpectrum.listening
        while (position < end) {
            var sum = 0f
            for (c in 0 until channels) {
                val at = position + c * bytesPerSample
                sum += if (bytesPerSample == 2) data.getShort(at) / 32768f else data.getFloat(at)
            }
            mono[filled++] = sum / channels
            position += frameBytes
            if (filled == n) {
                filled = 0
                frame(analyse)
            }
        }
    }

    private fun frame(analyse: Boolean) = synchronized(lock) {
        val duration = (n * 1_000_000_000L / sampleRate / speed.coerceIn(0.1f, 8f)).toLong()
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
        val at = audioNs
        audioNs += n * 1_000_000_000L / sampleRate
        if (!analyse) return@synchronized

        for (i in 0 until n) {
            val j = reversed[i]
            re[j] = mono[i] * window[i]
            im[j] = 0f
        }
        fft()

        // Magnitudes relative to a full-scale sine (0 dB), Hann window gain included.
        val scale = 4f / n
        var low = 0f
        val lowLimit = max(2, (150f * n / sampleRate).toInt())
        for (k in 1 until lowLimit) low += re[k] * re[k] + im[k] * im[k]
        for (b in 0 until AudioSpectrum.BANDS) {
            val from = edges[b]
            val to = max(edges[b + 1], from + 1)
            var power = 0f
            for (k in from until to) power += re[k] * re[k] + im[k] * im[k]
            val magnitude = sqrt(power / (to - from)) * scale
            val db = 20f * log10(magnitude + 1e-7f) + b * 1.6f // tilt: music thins out upwards
            // Each band keeps its own slowly falling ceiling, so quiet passages still move.
            peaks[b] = max(db, peaks[b] - 0.04f).coerceAtLeast(-34f)
            val floor = peaks[b] - 34f
            bands[b] = if (db < -72f) 0f else ((db - floor) / 34f).coerceIn(0f, 1f).pow(1.6f)
        }

        // An onset in the low end, well above its recent average, at a plausible tempo.
        lowAverage = if (lowAverage == 0f) low else lowAverage * 0.96f + low * 0.04f
        val beat = low > lowAverage * 1.6f && low * scale * scale > 1e-5f && at - lastBeatAudioNs > 280_000_000L
        if (beat) lastBeatAudioNs = at
        if (playing) {
            AudioSpectrum.publish(bands, beat, stamp)
        } else {
            if (pending.size >= MAX_HELD) pending.removeFirst()
            pending.addLast(Held(bands.copyOf(), beat, offset))
        }
    }

    private companion object {
        /** About three seconds of frames: more than any sink buffers. */
        const val MAX_HELD = 140
    }

    private fun bandEdges(rate: Int): IntArray {
        val top = min(14_000f, rate / 2f * 0.95f)
        val bottom = 40f
        return IntArray(AudioSpectrum.BANDS + 1) { i ->
            val hz = bottom * (top / bottom).pow(i / AudioSpectrum.BANDS.toFloat())
            (hz * n / rate).toInt().coerceIn(1, half)
        }
    }

    /** In-place iterative radix-2 FFT over [re]/[im], input already in bit-reversed order. */
    private fun fft() {
        var size = 2
        while (size <= n) {
            val halfSize = size / 2
            val step = n / size
            var start = 0
            while (start < n) {
                var k = 0
                for (j in start until start + halfSize) {
                    val wr = cosTable[k]
                    val wi = -sinTable[k]
                    val l = j + halfSize
                    val tr = wr * re[l] - wi * im[l]
                    val ti = wr * im[l] + wi * re[l]
                    re[l] = re[j] - tr
                    im[l] = im[j] - ti
                    re[j] += tr
                    im[j] += ti
                    k += step
                }
                start += size
            }
            size *= 2
        }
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
