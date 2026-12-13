package dev.ytlisten.core

import kotlin.math.exp
import kotlin.math.sin

/**
 * What the music sounds like right now, for visualizers: [BANDS] log-spaced levels from bass to
 * treble in 0..1, and when the last beat landed.
 *
 * The playback engine analyses audio before it is buffered for output and [publish]es each frame
 * stamped with when it will actually be heard; [read] looks frames up by wall-clock time, so what
 * is drawn lines up with what is audible. Process-wide (the service and the UI share a process).
 */
object AudioSpectrum {
    const val BANDS = 12

    /** Set by the UI while something is drawing levels. The analyser does no work otherwise. */
    @Volatile var listening: Boolean = false

    /** Debug/demo builds: synthesize a steady groove instead of reading real audio. */
    @Volatile var simulated: Boolean = false

    /** Time from a frame leaving the audio sink to it reaching the speaker. */
    private const val OUTPUT_LATENCY_NS = 60_000_000L

    /** A frame older than this at the moment of reading means playback stopped: read silence. */
    private const val STALE_NS = 180_000_000L

    private const val HISTORY = 128
    private val lock = Any()
    private val times = LongArray(HISTORY)
    private val levels = Array(HISTORY) { FloatArray(BANDS) }
    private val beats = BooleanArray(HISTORY)
    private var head = 0
    private var count = 0

    /** Records the levels the listener will hear at [heardAtNanos] (System.nanoTime). */
    fun publish(bands: FloatArray, beat: Boolean, heardAtNanos: Long) = synchronized(lock) {
        head = (head + 1) % HISTORY
        times[head] = heardAtNanos
        bands.copyInto(levels[head], endIndex = BANDS)
        beats[head] = beat
        if (count < HISTORY) count++
    }

    /** Forgets everything (a seek or a new track: the buffered audio was thrown away). */
    fun clear() = synchronized(lock) { count = 0 }

    /**
     * Writes the levels audible at [nowNanos] into [out] and returns the seconds since the last
     * beat at that moment ([Float.MAX_VALUE] when there has been none recently).
     */
    fun read(nowNanos: Long, out: FloatArray): Float {
        if (simulated) return simulate(nowNanos, out)
        val target = nowNanos - OUTPUT_LATENCY_NS
        synchronized(lock) {
            out.fill(0f)
            var beatAge = Float.MAX_VALUE
            // Newest first: find the frame playing at the target time, and the beat before it.
            var found = -1
            for (i in 0 until count) {
                val index = Math.floorMod(head - i, HISTORY)
                val t = times[index]
                if (t > target) continue
                if (found < 0) found = index
                if (beats[index]) {
                    beatAge = (target - t) / 1e9f
                    break
                }
                if (target - t > 2_000_000_000L) break
            }
            if (found < 0 || target - times[found] > STALE_NS) return beatAge
            // Blend towards the next frame for smooth motion between analyses.
            val next = (found + 1) % HISTORY
            val span = times[next] - times[found]
            val t = if (found != head && span > 0) ((target - times[found]).toFloat() / span).coerceIn(0f, 1f) else 0f
            for (b in 0 until BANDS) out[b] = levels[found][b] * (1 - t) + (if (t > 0f) levels[next][b] else 0f) * t
            return beatAge
        }
    }

    /** A 120 bpm groove: a kick on every beat, a snare on two and four, hats in between. */
    private fun simulate(nowNanos: Long, out: FloatArray): Float {
        val seconds = nowNanos / 1e9
        val beatLength = 0.5
        val phase = (seconds % beatLength) / beatLength
        val bar = ((seconds / beatLength).toLong() % 4).toInt()
        val kick = exp(-phase * 7.0).toFloat()
        val snare = if (bar % 2 == 1) exp(-phase * 9.0).toFloat() else 0f
        val hat = exp(-((phase + 0.5) % 1.0) * 14.0).toFloat()
        for (b in 0 until BANDS) {
            val x = b / (BANDS - 1f)
            val pad = 0.28f + 0.16f * sin(seconds * (0.7 + b * 0.37) + b * 1.7).toFloat()
            val low = kick * (1f - x).coerceAtLeast(0f) * 1.1f
            val mid = snare * (1f - kotlin.math.abs(x - 0.5f) * 2.2f).coerceAtLeast(0f)
            val high = hat * (x - 0.55f).coerceAtLeast(0f) * 1.8f
            out[b] = (pad * (0.9f - 0.4f * x) + low + mid + high).coerceIn(0f, 1f)
        }
        return (phase * beatLength).toFloat()
    }
}
