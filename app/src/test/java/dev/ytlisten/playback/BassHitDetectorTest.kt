package dev.ytlisten.playback

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BassHitDetectorTest {

    private class Hit(val seconds: Double, val strength: Float)

    /** A synthetic mix, one layer added at a time. */
    private class Mix(val rate: Int, seconds: Double) {
        val samples = FloatArray((rate * seconds).toInt())
        private val random = Random(7)

        /** A kick: a pitch drop from about 120 Hz to 50 Hz with a short decay. */
        fun kick(at: Double, gain: Float = 0.7f) {
            val start = (at * rate).toInt()
            var phase = 0.0
            for (i in 0 until (0.3 * rate).toInt()) {
                val t = i.toDouble() / rate
                phase += 2 * PI * (50 + 70 * exp(-t / 0.02)) / rate
                add(start + i, (gain * exp(-t / 0.12) * sin(phase)).toFloat())
            }
        }

        /** A hi-hat: a burst of bright noise. */
        fun hat(at: Double, gain: Float = 0.3f) {
            val start = (at * rate).toInt()
            var last = 0f
            for (i in 0 until (0.06 * rate).toInt()) {
                val noise = random.nextFloat() * 2 - 1
                add(start + i, (gain * exp(-i.toDouble() / rate / 0.015) * (noise - last)).toFloat())
                last = noise
            }
        }

        fun tone(hz: Double, gain: Float, from: Double = 0.0, until: Double = samples.size.toDouble() / rate) {
            for (i in (from * rate).toInt() until minOf(samples.size, (until * rate).toInt())) {
                add(i, (gain * sin(2 * PI * hz * i / rate)).toFloat())
            }
        }

        fun hiss(gain: Float) {
            for (i in samples.indices) add(i, gain * (random.nextFloat() * 2 - 1))
        }

        private fun add(i: Int, value: Float) {
            if (i in samples.indices) samples[i] += value
        }

        fun hits(): List<Hit> {
            val detector = BassHitDetector(rate)
            return buildList {
                for (s in samples) {
                    val strength = detector.add(s)
                    if (strength > 0f) add(Hit(detector.hitSample.toDouble() / rate, strength))
                }
            }
        }
    }

    private fun beat(rate: Int = 48_000, kicks: Boolean = true): Mix = Mix(rate, 4.0).apply {
        tone(440.0, 0.06f)
        tone(659.0, 0.05f)
        for (n in 0 until 8) {
            if (kicks) kick(0.25 + n * 0.5)
            hat(0.5 + n * 0.5)
        }
    }

    private fun assertOnKicks(hits: List<Hit>, kicks: List<Double>) {
        assertEquals("one hit per kick: ${hits.map { it.seconds }}", kicks.size, hits.size)
        hits.zip(kicks).forEach { (hit, kick) ->
            // Placed at the kick's start, give or take the envelope's attack.
            assertTrue("hit at ${hit.seconds} for the kick at $kick", hit.seconds - kick in -0.002..0.015)
        }
    }

    @Test fun findsEveryKickInABeat() {
        assertOnKicks(beat().hits(), List(8) { 0.25 + it * 0.5 })
    }

    @Test fun findsKicksAt44100Hz() {
        assertOnKicks(beat(rate = 44_100).hits(), List(8) { 0.25 + it * 0.5 })
    }

    @Test fun hiHatsAndPadsAloneNeverHit() {
        assertEquals(0, beat(kicks = false).hits().size)
    }

    @Test fun silenceAndHissNeverHit() {
        assertEquals(0, Mix(48_000, 3.0).hits().size)
        assertEquals(0, Mix(48_000, 3.0).apply { hiss(0.02f) }.hits().size)
    }

    @Test fun filterAndEnvelopeTailsSettleToZeroAfterAnImpulse() {
        val rate = 48_000
        val detector = BassHitDetector(rate)
        detector.add(0.5f)
        repeat(2 * rate) { detector.add(0f) }

        // Inspect the state directly to make the regression check independent of CPU timing.
        fun field(owner: Any, name: String) =
            owner.javaClass.getDeclaredField(name).apply { isAccessible = true }

        assertEquals(0.0, field(detector, "envelope").getDouble(detector), 0.0)
        for (name in listOf("lowA", "lowB")) {
            val filter = checkNotNull(field(detector, name).get(detector))
            assertEquals(0.0, field(filter, "y1").getDouble(filter), 0.0)
            assertEquals(0.0, field(filter, "y2").getDouble(filter), 0.0)
        }
    }

    @Test fun aHeldBassNoteCountsOnceWhenItStarts() {
        val hits = Mix(48_000, 4.0).apply { tone(55.0, 0.35f, from = 0.5) }.hits()
        assertEquals(1, hits.size)
        assertTrue(abs(hits.single().seconds - 0.5) < 0.015)
    }

    @Test fun kicksOverAHeldBassStillCount() {
        val mix = Mix(48_000, 4.0).apply {
            tone(41.0, 0.2f)
            for (n in 0 until 6) kick(0.5 + n * 0.5)
        }
        // The bass note starting at 0 may count too; every kick must.
        val hits = mix.hits().filter { it.seconds > 0.2 }
        assertOnKicks(hits, List(6) { 0.5 + it * 0.5 })
    }

    @Test fun louderKicksBuzzHarder() {
        val hits = Mix(48_000, 4.0).apply {
            for (n in 0 until 8) kick(0.25 + n * 0.5, gain = if (n % 2 == 0) 0.8f else 0.3f)
        }.hits()
        assertEquals(8, hits.size)
        val loud = hits.filterIndexed { i, _ -> i % 2 == 0 }.drop(1)
        val soft = hits.filterIndexed { i, _ -> i % 2 == 1 }
        assertTrue("loud ${loud.map { it.strength }} soft ${soft.map { it.strength }}",
            loud.minOf { it.strength } > soft.maxOf { it.strength } + 0.2f)
        assertTrue(hits.all { it.strength in 0f..1f })
    }

    @Test fun fastRollsAreCappedAtTenAHit() {
        // A drum roll every 50 ms: too fast to feel as separate pulses.
        val hits = Mix(48_000, 2.0).apply { for (n in 0 until 36) kick(0.1 + n * 0.05, gain = 0.6f) }.hits()
        assertTrue("${hits.size} hits", hits.size <= 20)
        hits.zipWithNext().forEach { (a, b) -> assertTrue(b.seconds - a.seconds >= 0.099) }
    }
}
