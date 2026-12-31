package dev.ytlisten.download

import java.io.IOException

/**
 * Takes the AAC audio out of an MPEG transport stream and drops the rest, as it arrives. X's livestream replays only
 * come with the picture, which is most of the data: this keeps it off the disk. What comes out are ADTS frames, a
 * playable .aac file in themselves, so segments can simply follow each other.
 *
 * Use one instance per segment; each segment repeats the tables that say where its audio is.
 */
internal class TransportStreamAudio(private val write: (ByteArray, Int, Int) -> Unit) {
    private val packet = ByteArray(PACKET)
    private var filled = 0
    private var tablePid = -1
    private var audioPid = -1

    fun feed(data: ByteArray, count: Int) {
        var at = 0
        while (at < count) {
            val n = minOf(PACKET - filled, count - at)
            data.copyInto(packet, filled, at, at + n)
            filled += n
            at += n
            if (filled == PACKET) {
                read()
                filled = 0
            }
        }
    }

    /** Call after the last byte. */
    fun finish() {
        if (filled != 0) throw IOException("Incomplete transport stream")
    }

    private fun u8(i: Int) = packet[i].toInt() and 0xff
    private fun pid(i: Int) = (u8(i) and 0x1f shl 8) or u8(i + 1)
    private fun length(i: Int) = (u8(i) and 0x0f shl 8) or u8(i + 1)

    private fun read() {
        if (u8(0) != SYNC) throw IOException("Damaged transport stream")
        val starts = u8(1) and 0x40 != 0
        val control = u8(3) shr 4 and 3
        var at = 4
        if (control and 2 != 0) at += 1 + u8(4) // adaptation field
        if (control and 1 == 0 || at >= PACKET) return
        when (pid(1)) {
            0 -> if (starts) readPrograms(at + 1 + u8(at))
            tablePid -> if (starts && audioPid < 0) readTracks(at + 1 + u8(at))
            audioPid -> {
                if (starts) {
                    if (at + 9 > PACKET) throw IOException("Damaged transport stream")
                    at += 9 + u8(at + 8) // packet header, with the timestamps
                }
                if (at < PACKET) write(packet, at, PACKET - at)
            }
        }
    }

    private fun readPrograms(at: Int) {
        if (at + 12 <= PACKET) tablePid = pid(at + 10)
    }

    private fun readTracks(at: Int) {
        if (at + 12 > PACKET) return
        val end = minOf(at + 3 + length(at + 1) - 4, PACKET)
        var i = at + 12 + length(at + 10)
        while (i + 5 <= end) {
            if (u8(i) == AAC) {
                audioPid = pid(i + 1)
                return
            }
            i += 5 + length(i + 3)
        }
    }

    companion object {
        const val PACKET = 188
        const val SYNC = 0x47
        private const val AAC = 0x0f
    }
}
