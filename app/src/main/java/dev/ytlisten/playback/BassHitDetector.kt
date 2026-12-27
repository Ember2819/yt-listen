package dev.ytlisten.playback

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Finds the hits in a song's low end (kick drums, bass notes) for [HapticBass]. Plain arithmetic on mono samples,
 * so it runs on the playback thread and in unit tests alike.
 *
 * The samples pass a fourth-order low-pass at [CUTOFF_HZ]. An envelope follower turns what's left into a level,
 * read every [BLOCK_S]. A hit starts where that level jumps by [RISE_DB] over the quietest of the last 40 ms,
 * stands above the song's recent bass and is loud enough to matter. It is reported once its level peaks, a few
 * blocks on, with a strength from that peak, and placed at the sample where it started. Audio reaches the tap well
 * before it is heard, so the wait for the peak costs nothing.
 */
internal class BassHitDetector(sampleRate: Int) {
    private val block = max(1, (sampleRate * BLOCK_S).roundToInt())
    private val blockSeconds = block.toFloat() / sampleRate
    private val lowA = Biquad.lowPass(sampleRate, CUTOFF_HZ, 0.5411961)
    private val lowB = Biquad.lowPass(sampleRate, CUTOFF_HZ, 1.3065630)
    private val attack = 1.0 - exp(-1.0 / (sampleRate * ATTACK_S))
    private val release = 1.0 - exp(-1.0 / (sampleRate * RELEASE_S))
    private val averageRate = 1f - exp(-blockSeconds / AVERAGE_S)
    private val loudestFall = LOUDEST_FALL_DB_PER_S * blockSeconds
    private val refractory = (sampleRate * REFRACTORY_S).toLong()

    private var envelope = 0.0
    private var inBlock = 0
    private val recent = FloatArray(LOOKBACK_BLOCKS) { SILENT_DB }
    private var recentAt = 0
    private var average = SILENT_DB
    private var loudest = SILENT_DB

    private var rising = false
    private var peak = SILENT_DB
    private var risingBlocks = 0
    private var lastStart = Long.MIN_VALUE / 2

    /** Samples fed so far. */
    var seen = 0L
        private set

    /** Where the hit [add] last reported started, counted like [seen]. */
    var hitSample = 0L
        private set

    /** Feeds one sample (-1..1). Returns the strength (0..1] of a hit that just completed, else 0. */
    fun add(sample: Float): Float {
        val y = lowB.next(lowA.next(sample.toDouble()))
        val power = y * y
        envelope += (power - envelope) * (if (power > envelope) attack else release)
        seen++
        if (++inBlock < block) return 0f
        inBlock = 0
        // Decaying IIR state can get stuck at subnormal values and slow every sample of silence.
        lowA.clearQuietTail()
        lowB.clearQuietTail()
        if (envelope < TAIL_FLOOR) envelope = 0.0
        return onBlock(10f * log10((envelope + 1e-12).toFloat()))
    }

    private fun onBlock(level: Float): Float {
        var quietest = recent[0]
        for (value in recent) if (value < quietest) quietest = value
        recent[recentAt] = level
        recentAt = (recentAt + 1) % LOOKBACK_BLOCKS
        average += (level - average) * averageRate
        loudest = max(level, loudest - loudestFall)

        if (rising) {
            peak = max(peak, level)
            risingBlocks++
            if (level < peak - PEAK_DROP_DB || risingBlocks >= PEAK_BLOCKS) {
                rising = false
                return ((peak - (loudest - STRENGTH_RANGE_DB)) / STRENGTH_RANGE_DB).coerceIn(MIN_STRENGTH, 1f)
            }
            return 0f
        }
        val start = seen - block
        if (level - quietest >= RISE_DB &&
            level >= average + ABOVE_AVERAGE_DB &&
            level >= MIN_DB &&
            level >= loudest - RANGE_DB &&
            start - lastStart >= refractory
        ) {
            rising = true
            peak = level
            risingBlocks = 0
            lastStart = start
            hitSample = start
        }
        return 0f
    }

    /** A second-order IIR filter (RBJ cookbook), in doubles: a cutoff this low needs the precision. */
    private class Biquad(
        private val b0: Double, private val b1: Double, private val b2: Double,
        private val a1: Double, private val a2: Double,
    ) {
        private var x1 = 0.0
        private var x2 = 0.0
        private var y1 = 0.0
        private var y2 = 0.0

        fun next(x: Double): Double {
            val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1; x1 = x
            y2 = y1; y1 = y
            return y
        }

        fun clearQuietTail() {
            if (abs(y1) < TAIL_FLOOR && abs(y2) < TAIL_FLOOR) {
                y1 = 0.0
                y2 = 0.0
            }
        }

        companion object {
            fun lowPass(sampleRate: Int, hz: Double, q: Double): Biquad {
                val w = 2 * PI * hz / sampleRate
                val alpha = sin(w) / (2 * q)
                val a0 = 1 + alpha
                val c = cos(w)
                return Biquad((1 - c) / 2 / a0, (1 - c) / a0, (1 - c) / 2 / a0, -2 * c / a0, (1 - alpha) / a0)
            }
        }
    }

    companion object {
        const val CUTOFF_HZ = 140.0
        const val BLOCK_S = 0.004f
        private const val ATTACK_S = 0.004
        private const val RELEASE_S = 0.03
        /** 40 ms of blocks: how far back a rise is measured from. */
        private const val LOOKBACK_BLOCKS = 10
        private const val RISE_DB = 6f
        /** Quieter than this (relative to a full-scale bass tone) never counts: hi-hat spill, hiss, quiet songs. */
        private const val MIN_DB = -32f
        /** A hit must come within this of the loudest bass heard lately. */
        private const val RANGE_DB = 18f
        private const val AVERAGE_S = 0.5f
        private const val ABOVE_AVERAGE_DB = 1.5f
        private const val LOUDEST_FALL_DB_PER_S = 3f
        private const val PEAK_BLOCKS = 8
        private const val PEAK_DROP_DB = 1f
        private const val REFRACTORY_S = 0.1
        private const val STRENGTH_RANGE_DB = 15f
        private const val MIN_STRENGTH = 0.15f
        private const val SILENT_DB = -120f
        /** Far below the envelope's 1e-12 measurement floor. */
        private const val TAIL_FLOOR = 1e-24
    }
}
