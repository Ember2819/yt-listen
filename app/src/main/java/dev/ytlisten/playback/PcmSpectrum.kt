package dev.ytlisten.playback

import dev.ytlisten.core.AudioSpectrum
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Shared band levels for one window of normalized mono PCM. The result is reused on the next call. */
internal class PcmSpectrum {
    private val n = WINDOW_SIZE
    private val half = n / 2
    private val window = FloatArray(n) { (0.5 - 0.5 * cos(2 * PI * it / (n - 1))).toFloat() }
    private val cosTable = FloatArray(half) { cos(2 * PI * it / n).toFloat() }
    private val sinTable = FloatArray(half) { sin(2 * PI * it / n).toFloat() }
    private val reversed = IntArray(n).also { table ->
        val bits = Integer.numberOfTrailingZeros(n)
        for (i in 0 until n) table[i] = Integer.reverse(i) ushr (32 - bits)
    }
    private val re = FloatArray(n)
    private val im = FloatArray(n)
    private val bands = FloatArray(AudioSpectrum.BANDS)
    private val peaks = FloatArray(AudioSpectrum.BANDS) { -30f }
    private var edges = IntArray(AudioSpectrum.BANDS + 1)

    fun reset(sampleRate: Int) {
        peaks.fill(-30f)
        edges = bandEdges(sampleRate)
    }

    fun analyze(mono: FloatArray): FloatArray {
        for (i in 0 until n) {
            val j = reversed[i]
            re[j] = mono[i] * window[i]
            im[j] = 0f
        }
        fft()

        // Magnitudes relative to a full-scale sine (0 dB), Hann window gain included.
        val scale = 4f / n
        for (b in 0 until AudioSpectrum.BANDS) {
            val from = edges[b]
            val to = max(edges[b + 1], from + 1)
            var power = 0f
            for (k in from until to) power += re[k] * re[k] + im[k] * im[k]
            val magnitude = sqrt(power / (to - from)) * scale
            val db = 20f * log10(magnitude + 1e-7f) + b * 1.2f // tilt: music thins out upwards
            // Each band keeps its own slowly falling ceiling, so quiet passages still move.
            peaks[b] = max(db, peaks[b] - 0.04f).coerceAtLeast(-34f)
            val floor = peaks[b] - 34f
            bands[b] = if (db < -72f) 0f else ((db - floor) / 34f).coerceIn(0f, 1f).pow(1.6f)
        }
        return bands
    }

    private fun bandEdges(rate: Int): IntArray {
        val top = min(14_000f, rate / 2f * 0.95f)
        val bottom = 40f
        // Separate low bins even where two logarithmic boundaries would round to the same bin.
        var previous = 0
        return IntArray(AudioSpectrum.BANDS + 1) { i ->
            val hz = bottom * (top / bottom).pow(i / AudioSpectrum.BANDS.toFloat())
            previous = (hz * n / rate).toInt().coerceIn(previous + 1, half - AudioSpectrum.BANDS + i)
            previous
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

    companion object {
        const val WINDOW_SIZE = 1024
    }
}
