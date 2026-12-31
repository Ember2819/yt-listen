package dev.ytlisten.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.serialization.Serializable
import java.util.UUID

/** Only explicit changes need clocks. Absence means the value predates sync. */
@Serializable
internal enum class Field {
    SAVE, DELETE, FAVORITE, POSITION, TITLE, CHANNEL, UNSAVE_CHANNEL,
    LIST, DELETE_LIST, NAME, ADD, REMOVE, ORDER, CLEAR, LINK, LEGACY
}

@Serializable
@Entity(tableName = "sync_marks", primaryKeys = ["field", "id", "member"], indices = [Index("stamp")])
internal data class SyncMark(val field: Field, val id: String, val member: String = "", val stamp: String)

/** A null day on the wire would complicate SQLite primary keys. Reserve -1 for saved-track plays. */
@Serializable
@Entity(tableName = "contributions", primaryKeys = ["id", "day", "writer"])
internal data class Contribution(val id: String, val day: Long, val writer: String, val plays: Int, val ms: Long = 0)

@Dao
internal interface SyncDao {
    @Query("SELECT MAX(stamp) FROM sync_marks")
    suspend fun latest(): String?

    @Query("SELECT * FROM sync_marks")
    suspend fun marks(): List<SyncMark>

    @Query("SELECT stamp FROM sync_marks WHERE field = :field AND id = :id AND member = ''")
    suspend fun stamp(field: Field, id: String): String?

    @Query("SELECT * FROM sync_marks WHERE id IN (:raw, :scoped) OR member IN (:raw, :scoped)")
    suspend fun songMarks(raw: String, scoped: String): List<SyncMark>

    @Query("SELECT * FROM sync_marks WHERE field = 'LINK'")
    suspend fun links(): List<SyncMark>

    @Delete
    suspend fun removeMarks(rows: List<SyncMark>)

    @Query("DELETE FROM sync_marks")
    suspend fun clearMarks()

    @Upsert
    suspend fun mark(row: SyncMark)

    @Upsert
    suspend fun markAll(rows: List<SyncMark>)

    @Query("SELECT * FROM contributions")
    suspend fun contributions(): List<Contribution>

    @Query("SELECT * FROM contributions WHERE day = -1")
    suspend fun trackPlays(): List<Contribution>

    @Query("SELECT * FROM contributions WHERE id = :id AND day = :day AND writer = :writer")
    suspend fun get(id: String, day: Long, writer: String): Contribution?

    @Upsert
    suspend fun putAll(rows: List<Contribution>)

    @Query("DELETE FROM contributions WHERE day = -1 AND id = :id")
    suspend fun forgetTrack(id: String)

    @Query("SELECT * FROM contributions WHERE id = :id")
    suspend fun forTrack(id: String): List<Contribution>

    @Query("DELETE FROM contributions WHERE id = :id")
    suspend fun forgetAllFor(id: String)

    @Query("DELETE FROM contributions WHERE day != -1")
    suspend fun forgetStats()

    @Query("DELETE FROM contributions")
    suspend fun clear()
}

internal const val MAX_CLOCK_SKEW_MS = 86_400_000L

/** Project an out-of-range local clock without mutating the journal before peer
 * validation. A failed exchange with a slow local clock must leave edits untouched. */
internal fun List<SyncMark>.withCorrectedClock(now: Long = System.currentTimeMillis()): List<SyncMark> {
    if (none { it.stamp.take(13).toLong() > now + MAX_CLOCK_SKEW_MS }) return this
    val times = asSequence().map { it.stamp }.filter { it.take(13).toLong() > now }
        .distinct().sorted().mapIndexed { index, stamp ->
            stamp to ((now + index + 1).toString().padStart(13, '0') + stamp.drop(13))
        }.toMap()
    return map { mark -> times[mark.stamp]?.let { mark.copy(stamp = it) } ?: mark }
}

// Called inside the same Room transaction as the corresponding edit.
internal suspend fun SyncDao.tick(): String {
    val last = latest()?.take(13)?.toLong() ?: 0
    return maxOf(System.currentTimeMillis(), last + 1).toString().padStart(13, '0') + UUID.randomUUID()
}

internal suspend fun SyncDao.changed(field: Field, id: String, member: String = "") =
    mark(SyncMark(field, id, member, tick()))

internal suspend fun SyncDao.increment(id: String, day: Long, writer: String, plays: Int, ms: Long = 0) {
    val old = get(id, day, writer) ?: Contribution(id, day, writer, 0)
    putAll(listOf(old.copy(plays = old.plays + plays, ms = old.ms + ms)))
}

internal val SYNC_UUID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
