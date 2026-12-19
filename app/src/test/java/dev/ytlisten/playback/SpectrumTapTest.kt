package dev.ytlisten.playback

import androidx.media3.common.C
import dev.ytlisten.core.AudioSpectrum
import dev.ytlisten.ui.dither.VisualizerLevels
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpectrumTapTest {
    private val outputDelay = 60_000_000L

    @After fun reset() {
        AudioSpectrum.listening = false
        AudioSpectrum.clear()
    }

    private fun read(at: Long) = FloatArray(AudioSpectrum.BANDS).also { AudioSpectrum.read(at + outputDelay, it) }

    private fun tone(bin: Int, listening: Boolean = true): FloatArray {
        val tap = SpectrumTap()
        AudioSpectrum.listening = listening
        tap.flush(48_000, 2, C.ENCODING_PCM_16BIT)
        val pcm = ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN)
        repeat(1024) { i ->
            val sample = (24_000 * sin(2.0 * PI * bin * i / 1024)).toInt().toShort()
            pcm.putShort(sample).putShort(sample)
        }
        pcm.flip()
        tap.handleBuffer(pcm)
        assertEquals(0, pcm.position())
        tap.onPlayingChanged(true)
        return read(System.nanoTime())
    }

    @Test fun steadyTonesWithoutBeatsLightDifferentBands() {
        val bass = tone(2) // 94 Hz
        val voice = tone(22) // 1031 Hz
        val treble = tone(192) // 9000 Hz
        assertTrue(bass.take(5).max() > 0.8f && bass.takeLast(5).max() < 0.1f)
        assertTrue(voice.slice(5..10).max() > 0.8f && voice.take(4).max() < 0.1f)
        assertTrue(treble.takeLast(5).max() > 0.8f && treble.take(5).max() < 0.1f)
    }

    @Test fun silenceAndDisabledAnalysisPublishNoEnergy() {
        assertTrue(tone(0).all { it == 0f })
        assertTrue(tone(22, listening = false).all { it == 0f })
    }

    @Test fun interpolationUsesPresentationTimeAndExpires() {
        val a = FloatArray(AudioSpectrum.BANDS).apply { this[1] = 1f }
        val b = FloatArray(AudioSpectrum.BANDS).apply { this[12] = 1f }
        AudioSpectrum.publish(a, 100_000_000)
        AudioSpectrum.publish(b, 120_000_000)
        assertTrue(read(90_000_000).all { it == 0f })
        assertEquals(0.5f, read(110_000_000)[1], 0.001f)
        assertEquals(0.5f, read(110_000_000)[12], 0.001f)
        assertTrue(read(400_000_000).all { it == 0f })
        AudioSpectrum.clear()
        assertTrue(read(120_000_000).all { it == 0f })
    }

    @Test fun stoppedLevelsSettleAndStopInvalidating() {
        val levels = VisualizerLevels()
        AudioSpectrum.publish(FloatArray(AudioSpectrum.BANDS) { 0.8f }, 100_000_000)
        assertTrue(levels.update(100_000_000 + outputDelay, true))
        assertTrue(levels.bands[0] > 0f)
        assertTrue(levels.peaks[0] >= levels.bands[0])
        repeat(160) { levels.update(180_000_000L + it * 20_000_000L, false) }
        assertEquals(0f, levels.bands.max())
        assertEquals(0f, levels.peaks.max())
        val frame = levels.frame
        assertTrue(!levels.update(4_000_000_000, false))
        assertEquals(frame, levels.frame)
    }

    @Test fun capsHoldTheirHighThenFallBehindTheBars() {
        val levels = VisualizerLevels()
        AudioSpectrum.publish(FloatArray(AudioSpectrum.BANDS) { 0.9f }, 100_000_000)
        val start = 100_000_000 + outputDelay
        levels.update(start, true)
        val high = levels.peaks[3]
        // Silence from here: the bars drop straight away, the caps wait a moment.
        fun at(ms: Long) {
            var t = start + 16_000_000L
            while (t <= start + ms * 1_000_000L) {
                levels.update(t, false)
                t += 16_000_000L
            }
        }
        at(200)
        assertEquals(high, levels.peaks[3], 0f)
        assertTrue(levels.bands[3] < high)
        val levels2 = levels.peaks[3]
        at(700)
        assertTrue(levels.peaks[3] < levels2)
        assertTrue(levels.peaks[3] >= levels.bands[3])
    }
}
