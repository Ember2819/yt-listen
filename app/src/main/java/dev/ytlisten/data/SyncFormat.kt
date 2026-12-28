package dev.ytlisten.data

import dev.ytlisten.core.NavidromeId
import dev.ytlisten.data.Field.*
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream

internal class SyncSizeException : IllegalArgumentException()
internal class SyncClockException : IllegalArgumentException()

/** Strict, bounded UTF-8 JSON. No compressed input or polymorphic payloads. */
@OptIn(ExperimentalSerializationApi::class)
internal object SyncFormat {
    const val LIMIT = 8 * 1024 * 1024
    private val channel = Regex("[A-Za-z0-9_-]{1,100}")
    private const val MAX_DATE = 4_102_444_800_000L // 2100-01-01

    fun encode(state: SyncState): ByteArray {
        val out = ByteArrayOutputStream()
        write(state, out)
        return out.toByteArray()
    }

    // A valid pair of snapshots may have a union too large to sync again. Check before committing it.
    fun checkFits(state: SyncState) = write(state, null)

    private fun write(state: SyncState, target: OutputStream?) {
        validate(state)
        val out = object : OutputStream() {
            var remaining = LIMIT

            override fun write(b: Int) {
                if (remaining-- <= 0) throw SyncSizeException()
                target?.write(b)
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                if (len > remaining) throw SyncSizeException()
                remaining -= len
                target?.write(b, off, len)
            }
        }
        Json.encodeToStream(SyncState.serializer(), state, out)
    }

    fun decode(bytes: ByteArray): SyncState {
        if (bytes.size > LIMIT) throw SyncSizeException()
        require(bytes.isNotEmpty())
        return Json.decodeFromStream(SyncState.serializer(), bytes.inputStream()).also(::validate)
    }

    fun validate(s: SyncState) {
        if (s.daily.size > 60_000 || s.counters.size > 100_000 || s.marks.size > 100_000 ||
            s.playlists.size > 5_000 || s.playlists.sumOf { it.entries.size.toLong() } > 100_000
        ) throw SyncSizeException()
        val safe = LibraryBackup.validate(BackupFile(LibraryBackup.FORMAT, LibraryBackup.VERSION,
            tracks = s.tracks, channels = s.channels))
        require(safe.tracks == s.tracks && safe.channels == s.channels)
        require(s.tracks.all {
            it.addedAt <= MAX_DATE && (it.lastPlayedAt ?: 0) <= MAX_DATE && it.playCount == 0 && it.playSources.isEmpty()
        })
        require(s.channels.none { it.autoDownload || it.addedAt > MAX_DATE })
        val saved = s.tracks.mapTo(HashSet()) { it.id }
        val listIds = HashSet<String>()
        for (p in s.playlists) {
            require(SYNC_UUID.matches(p.id) && listIds.add(p.id) && p.createdAt in 0..MAX_DATE)
            require(p.name == LibraryBackup.playlistName(p.name))
            val members = HashSet<String>()
            require(p.entries.all { it.id in saved && members.add(it.id) && it.position in 0..10_000_000 })
        }
        fun track(id: String) = id.length in 1..200 && LibraryBackup.isSupportedTrackId(id)
        val daily = HashSet<Pair<String, Long>>()
        require(s.daily.all {
            it.day in 0..47_482 && track(it.id) && daily.add(it.id to it.day) && it.title.length <= 1000 && it.channel.length <= 1000
        })
        val keys = HashSet<Triple<String, Long, String>>()
        for (c in s.counters) {
            require(c.writer.isEmpty() || SYNC_UUID.matches(c.writer))
            require(keys.add(Triple(c.id, c.day, c.writer)))
            require(c.plays in 0..100_000_000 && c.ms in 0..604_800_000)
            if (c.day == -1L) require(c.id in saved && c.ms == 0L) else require(c.id to c.day in daily)
        }
        require(s.counters.sumOf { it.plays.toLong() } <= 500_000_000)
        val totals = s.totals()
        require(daily.all { it in totals })
        val marks = HashSet<Triple<Field, String, String>>()
        val latest = System.currentTimeMillis() + MAX_CLOCK_SKEW_MS
        for (m in s.marks) {
            require(m.stamp.length == 49 && m.stamp.take(13).all { it in '0'..'9' })
            require(SYNC_UUID.matches(m.stamp.drop(13)))
            if (m.stamp.take(13).toLong() !in 1..latest) throw SyncClockException()
            require(marks.add(Triple(m.field, m.id, m.member)))
            if (m.field != ADD && m.field != REMOVE && m.field != ORDER && m.field != LINK && m.field != LEGACY) require(m.member.isEmpty())
            require(when (m.field) {
                CLEAR -> m.id.isEmpty()
                LINK -> NavidromeId.origin(m.id) != null && LibraryBackup.MATCH_KEY.matches(m.member)
                LEGACY -> NavidromeId.isLegacy(m.id) && LibraryBackup.MATCH_KEY.matches(m.member)
                SAVE, DELETE, FAVORITE, POSITION, TITLE -> track(m.id)
                CHANNEL, UNSAVE_CHANNEL -> channel.matches(m.id)
                LIST, DELETE_LIST, NAME -> SYNC_UUID.matches(m.id)
                ADD, REMOVE, ORDER -> SYNC_UUID.matches(m.id) && track(m.member)
            })
        }
    }
}
