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
 * playback thread) and publishes [AudioSpectrum] levels.
 *
 * Audio reaches this point ahead of the speaker by however much the sink has buffered, so each
 * analysis frame is stamped on a virtual clock that advances by the audio's own duration (scaled
 * by playback speed) and never falls behind the wall clock. That clock is what makes the visuals
 * land on the beat instead of a quarter second early.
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
    private var lastBeatAt = 0L

    /** When the next analysed frame will be heard. */
    @Volatile private var heardAt = 0L

    /** Playback speed, set from the player thread. */
    @Volatile var speed: Float = 1f

    /** Lead the clock had when playback paused, restored on resume (the buffer survives a pause). */
    private var pausedLead = 0L

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        sampleRate = sampleRateHz
        channels = channelCount
        this.encoding = encoding
        filled = 0
        heardAt = 0L
        lowAverage = 0f
        edges = bandEdges(sampleRateHz)
        AudioSpectrum.clear()
    }

    /** Called by the service when playback pauses or resumes. */
    fun onPlayingChanged(playing: Boolean) {
        val now = System.nanoTime()
        if (playing) {
            if (pausedLead > 0) heardAt = now + pausedLead
            pausedLead = 0
        } else {
            pausedLead = (heardAt - now).coerceIn(0L, 1_000_000_000L)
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

    private fun frame(analyse: Boolean) {
        val now = System.nanoTime()
        val duration = (n * 1_000_000_000L / sampleRate / speed.coerceIn(0.25f, 4f)).toLong()
        if (heardAt < now) heardAt = now
        val stamp = heardAt
        heardAt += duration
        if (!analyse) return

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
        val beat = low > lowAverage * 1.6f && low * scale * scale > 1e-5f && stamp - lastBeatAt > 280_000_000L
        if (beat) lastBeatAt = stamp
        AudioSpectrum.publish(bands, beat, stamp)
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
