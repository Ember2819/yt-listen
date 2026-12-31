package dev.ytlisten.playback

import dev.ytlisten.core.AudioSpectrum
import dev.ytlisten.platform.executable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import java.util.concurrent.atomic.AtomicBoolean

class DesktopPcmTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun decoderPlaysGeneratedNoiseAndProducesSpectrum() = runBlocking {
        requireFfmpeg()
        val wave = fixture(ms = 360, quiet = IntRange.EMPTY)
        AudioSpectrum.clear()
        AudioSpectrum.listening = true
        val sink = Capture()
        val player = DesktopPcmRun(0, DesktopAudioOptions(1f, false, false), { 0.5f }, { true }) { sink }
        try {
            assertTrue(decode(player, wave))
            assertEquals(360L, player.snapshot().positionMs)
            assertEquals(360L, player.snapshot().playedMs)
            assertEquals(360 * PCM_RATE / 1000 * PCM_FRAME_BYTES, sink.data.size())
            assertTrue(sink.data.toByteArray().any { it != 0.toByte() })
            assertTrue(sink.closed.get())
            val bands = FloatArray(AudioSpectrum.BANDS)
            AudioSpectrum.read(System.nanoTime() + AudioSpectrum.OUTPUT_LATENCY_NS, bands)
            assertTrue(bands.any { it > 0f })
        } finally {
            AudioSpectrum.listening = false
            AudioSpectrum.clear()
            player.close()
        }
    }

    @Test fun seekAndTempoRunThroughFfmpeg() = runBlocking {
        requireFfmpeg()
        val wave = fixture(ms = 1_200, quiet = IntRange.EMPTY)
        val sink = Capture()
        val player = DesktopPcmRun(200, DesktopAudioOptions(2f, false, true), { 1f }, { true }) { sink }
        assertTrue(decode(player, wave))
        val end = player.snapshot()
        assertTrue(end.playedMs in 450..550)
        assertTrue(end.positionMs in 1_100..1_300)
    }

    @Test fun skippingSilenceKeepsTheMediaPositionAndShortensOutput() = runBlocking {
        requireFfmpeg()
        val wave = fixture(ms = 1_200, quiet = 200 until 1_000)
        val sink = Capture()
        val player = DesktopPcmRun(0, DesktopAudioOptions(1f, true, false), { 1f }, { true }) { sink }
        assertTrue(decode(player, wave))
        assertEquals(1_200L, player.snapshot().positionMs)
        assertTrue(player.snapshot().playedMs in 500..580)
    }

    @Test fun stoppingClosesTheSinkEvenWhenItCannotAcceptMoreFrames() = runBlocking {
        requireFfmpeg()
        val sink = Capture(writable = 0)
        val opened = AtomicBoolean()
        val player = DesktopPcmRun(0, DesktopAudioOptions(1f, false, false), { 1f }, { true }) {
            sink.also { opened.set(true) }
        }
        val decode = async(Dispatchers.IO) {
            // A cancellation from close() is a normal termination.
            runCatching { player.play(fixture(ms = 1_200, quiet = IntRange.EMPTY), null) }
        }
        try {
            withTimeout(5_000) { while (!opened.get()) delay(5) }
            player.close()
            withTimeout(5_000) { decode.await() }
            assertTrue(sink.closed.get())
        } finally {
            player.close()
            decode.cancelAndJoin()
        }
    }

    @Test fun queueClockCannotSkipAudibleFramesWhenSilenceIsAheadOfTheSpeaker() {
        val clock = DesktopPcmTimeline(1_000, 2f)
        clock.append(PCM_RATE / 10)
        clock.skip(PCM_RATE)
        clock.append(PCM_RATE / 10)
        assertEquals(1_100L, clock.snapshot(PCM_RATE / 20L).positionMs)
        assertEquals(3_400L, clock.snapshot(PCM_RATE / 10L).bufferedMs)
        assertEquals(1_200L, clock.snapshot(PCM_RATE / 10L).positionMs)
        assertEquals(3_300L, clock.snapshot(PCM_RATE * 3L / 20).positionMs)
        assertFalse(clock.snapshot(PCM_RATE / 5L).queued)
    }

    @Test fun gainScalesSignedLittleEndianPcm() {
        val data = byteArrayOf(0x00, 0x40, 0x00, 0xc0.toByte(), 0xff.toByte(), 0x7f)
        applyDesktopGain(data, data.size, 0.5f)
        assertEquals(listOf(0, 32, 0, -32, 0, 64), data.map(Byte::toInt))
        applyDesktopGain(data, data.size, 0f)
        assertTrue(data.all { it == 0.toByte() })
    }

    private suspend fun decode(player: DesktopPcmRun, file: File): Boolean =
        withTimeout(15_000) { withContext(Dispatchers.IO) { player.play(file, null) } }

    private fun requireFfmpeg() {
        assumeTrue("FFmpeg must be installed or bundled for decoder tests", runCatching { executable("ffmpeg") }.isSuccess)
    }

    private fun fixture(ms: Int, quiet: IntRange) = temp.newFile("generated noise.wav").writeNoise(ms, quiet)

    private class Capture(writable: Int = Int.MAX_VALUE) : DesktopPcmSink {
        val data = ByteArrayOutputStream()
        val closed = AtomicBoolean()
        override var playedFrames = 0L
            private set
        override val writableBytes = writable
        override fun write(data: ByteArray, offset: Int, size: Int): Int {
            this.data.write(data, offset, size)
            playedFrames += size / PCM_FRAME_BYTES
            return size
        }
        override fun close() {
            closed.set(true)
        }
    }
}

internal fun File.writeNoise(ms: Int, quiet: IntRange = IntRange.EMPTY): File {
    val samples = ms * PCM_RATE / 1000
    val size = samples * 2
    val wave = ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN)
    wave.put("RIFF".toByteArray()).putInt(size + 36).put("WAVEfmt ".toByteArray())
    wave.putInt(16).putShort(1).putShort(1).putInt(PCM_RATE).putInt(PCM_RATE * 2).putShort(2).putShort(16)
    wave.put("data".toByteArray()).putInt(size)
    val noise = Random(18)
    repeat(samples) { i ->
        val value = if (i * 1000 / PCM_RATE in quiet) 0 else noise.nextInt(12_000) - 6_000
        wave.putShort(value.toShort())
    }
    return apply { writeBytes(wave.array()) }
}
