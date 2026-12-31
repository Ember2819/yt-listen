package dev.ytlisten.download

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException

class TransportStreamAudioTest {
    private fun media(name: String) = checkNotNull(javaClass.getResourceAsStream("/media/$name")).use { it.readBytes() }

    private fun extract(segment: ByteArray, chunk: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val audio = TransportStreamAudio(out::write)
        for (from in segment.indices step chunk) {
            val part = segment.copyOfRange(from, minOf(from + chunk, segment.size))
            audio.feed(part, part.size)
        }
        audio.finish()
        return out.toByteArray()
    }

    @Test fun onlyTheAudioIsKeptHoweverTheBytesArrive() {
        val expected = media("livestream.aac") // what ffmpeg extracts
        for (chunk in listOf(1, 100, 188, 189, 64 * 1024)) {
            val actual = extract(media("livestream0.ts"), chunk) + extract(media("livestream1.ts"), chunk)
            assertArrayEquals("chunks of $chunk", expected, actual)
        }
    }

    @Test fun aCutOrDamagedStreamIsAnError() {
        val segment = media("livestream0.ts")
        assertThrows(IOException::class.java) { extract(segment.copyOf(segment.size - 10), 1024) }
        assertThrows(IOException::class.java) { extract(segment.clone().also { it[188 * 3] = 0 }, 1024) }
    }

    @Test fun aStreamWithoutAudioGivesNothing() {
        val empty = ByteArray(188) { 0xff.toByte() }.also { it[0] = 0x47; it[1] = 0x1f; it[3] = 0x10 }
        assertEquals(0, extract(empty, 188).size)
    }
}
