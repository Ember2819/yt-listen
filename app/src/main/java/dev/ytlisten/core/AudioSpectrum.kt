package dev.ytlisten.core

import kotlin.math.sin

/**
 * Decoded audio levels shared by the service and the player, from bass to treble.
 * Frames arrive ahead of the speaker. Read by presentation time so drawing follows what is audible.
 */
object AudioSpectrum {
    const val BANDS = 16
    @Volatile var listening = false
    @Volatile var simulated = false // DemoActivity only

    /** How long decoded audio takes from the sink to the speaker, beyond what the sink has buffered. */
    const val OUTPUT_LATENCY_NS = 60_000_000L
    private const val STALE_NS = 180_000_000L
    private const val HISTORY = 128
    private val lock = Any()
    private val times = LongArray(HISTORY)
    private val levels = Array(HISTORY) { FloatArray(BANDS) }
    private var head = 0
    private var count = 0

    fun publish(bands: FloatArray, heardAtNanos: Long) = synchronized(lock) {
        head = (head + 1) % HISTORY
        times[head] = heardAtNanos
        bands.copyInto(levels[head], endIndex = BANDS)
        if (count < HISTORY) count++
    }

    fun clear() = synchronized(lock) { count = 0 }

    /** Interpolate adjacent analyses. Silence before preroll, after a seek, or if the sink stalls. */
    fun read(nowNanos: Long, out: FloatArray) {
        if (simulated) {
            val t = nowNanos / 1e9
            for (b in 0 until BANDS) {
                out[b] = (0.45 + 0.28 * sin(t * (1.6 + b * 0.17) + b) + 0.2 * sin(4 * t - b * 0.8))
                    .toFloat().coerceIn(0f, 1f)
            }
            return
        }
        val target = nowNanos - OUTPUT_LATENCY_NS
        synchronized(lock) {
            out.fill(0f)
            for (i in 0 until count) {
                val index = (head - i + HISTORY) % HISTORY
                val elapsed = target - times[index]
                if (elapsed < 0) continue
                if (elapsed > STALE_NS) return
                val next = (index + 1) % HISTORY
                val span = times[next] - times[index]
                if (i == 0 || span !in 1..STALE_NS) {
                    levels[index].copyInto(out)
                } else {
                    val mix = elapsed.toFloat() / span
                    for (b in 0 until BANDS) out[b] = levels[index][b] * (1 - mix) + levels[next][b] * mix
                }
                return
            }
        }
    }
}
