package dev.ytlisten.data

import dev.ytlisten.core.NavidromeId
import dev.ytlisten.data.Field.*
import kotlinx.serialization.Serializable

@Serializable
internal data class SyncPlaylist(val id: String, val name: String, val createdAt: Long, val entries: List<Entry>)

@Serializable
internal data class Entry(val id: String, val position: Int)

@Serializable
internal data class Daily(val id: String, val day: Long, val title: String, val channel: String)

/** The empty writer is the shared pre-sync baseline. Room stores it implicitly in the totals. */
@Serializable
internal data class SyncState(
    val tracks: List<BackupTrack>,
    val channels: List<BackupChannel>,
    val playlists: List<SyncPlaylist>,
    val daily: List<Daily>,
    val counters: List<Contribution>,
    val marks: List<SyncMark>,
) {
    fun totals() = counters.groupBy { it.id to it.day }.mapValues { (_, parts) ->
        val plays = parts.sumOf { it.plays.toLong() }
        require(plays in 0..100_000_000)
        parts.first().copy(writer = "", plays = plays.toInt(), ms = parts.sumOf { it.ms })
    }
}

private data class Key(val field: Field, val id: String, val member: String = "")
private val SyncMark.key get() = Key(field, id, member)

/** Join two complete replicas. Tombstones fence old values and their clocks out of a re-added row. */
internal fun SyncState.merge(peer: SyncState): SyncState {
    val sides = listOf(this, peer)
    val clocks = sides.map { state -> state.marks.associate { it.key to it.stamp } }
    val allMarks = (marks + peer.marks).associateByMax({ it.key }, { it.stamp })
    fun stamp(side: Int, field: Field, id: String, member: String = "") =
        clocks[side][Key(field, id, member)].orEmpty()
    fun removed(field: Field, id: String, member: String = "") =
        allMarks[Key(field, id, member)]?.stamp.orEmpty()
    fun live(side: Int, save: Field, delete: Field, id: String): Boolean {
        val tombstone = removed(delete, id)
        return tombstone.isEmpty() || stamp(side, save, id) > tombstone
    }

    val saved = sides.mapIndexed { i, s -> s.tracks.filter { live(i, SAVE, DELETE, it.id) }.associateBy { it.id } }
    val tracks = (saved[0].keys + saved[1].keys).sorted().map { id ->
        val a = saved[0][id] ?: return@map saved[1].getValue(id)
        val b = saved[1][id] ?: return@map a
        mergeTrackFields(a, b) { side, field -> stamp(side, field, id) }
    }

    val subscriptions = sides.mapIndexed { i, s ->
        s.channels.filter { live(i, CHANNEL, UNSAVE_CHANNEL, it.id) }.associateBy { it.id }
    }
    val channels = subscriptions.flatMap { it.values }.groupBy { it.id }.toSortedMap().values.map {
        it.maxWith(compareBy({ c -> c.addedAt }, { c -> c.name }, { c -> c.avatarUrl }))
    }

    val lists = sides.mapIndexed { i, s -> s.playlists.filter { live(i, LIST, DELETE_LIST, it.id) }.associateBy { it.id } }
    val members = sides.map { HashSet<Pair<String, String>>() }
    val playlists = (lists[0].keys + lists[1].keys).sorted().map { id ->
        val copies = lists.mapIndexedNotNull { i, values -> values[id]?.let { i to it } }
        val newest = copies.maxWith(compareBy({ stamp(it.first, NAME, id) }, { it.second.name }, { it.second.createdAt })).second
        val entries = copies.flatMap { (i, list) ->
            list.entries.mapNotNull { entry ->
                val deleted = maxOf(removed(REMOVE, id, entry.id), removed(DELETE, entry.id))
                if (entry.id !in saved[i] || deleted.isNotEmpty() && stamp(i, ADD, id, entry.id) <= deleted) {
                    null
                } else {
                    members[i] += id to entry.id
                    i to entry
                }
            }
        }.groupBy { it.second.id }.values.map { versions ->
            // Adding an entry also establishes its initial position. Only subsequent moves need ORDER.
            versions.maxWith(compareBy({
                maxOf(stamp(it.first, ORDER, id, it.second.id), stamp(it.first, ADD, id, it.second.id))
            }, { it.second.position })).second
        }.sortedWith(compareBy(Entry::position, Entry::id))
        newest.copy(entries = entries)
    }

    val clear = removed(CLEAR, "")
    fun current(i: Int) = stamp(i, CLEAR, "") == clear
    val daily = sides.flatMapIndexed { i, s -> if (current(i)) s.daily else emptyList() }
        .groupBy { it.id to it.day }.values.map { it.maxWith(compareBy(Daily::title, Daily::channel)) }
        .sortedWith(compareBy(Daily::id, Daily::day))
    val counters = sides.flatMapIndexed { i, s ->
        s.counters.filter { if (it.day == -1L) it.id in saved[i] else current(i) }
    }.groupBy { Triple(it.id, it.day, it.writer) }.values.map { parts ->
        parts.first().copy(plays = parts.maxOf { it.plays }, ms = parts.maxOf { it.ms })
    }.sortedWith(compareBy(Contribution::id, Contribution::day, Contribution::writer))

    val marks = sides.flatMapIndexed { i, s -> s.marks.filter { mark ->
        when (mark.field) {
            SAVE, FAVORITE, POSITION, TITLE -> mark.id in saved[i]
            CHANNEL -> mark.id in subscriptions[i]
            LIST, NAME -> mark.id in lists[i]
            ADD, ORDER -> mark.id to mark.member in members[i]
            DELETE, UNSAVE_CHANNEL, DELETE_LIST, REMOVE, CLEAR, LINK, LEGACY -> true
        }
    } }.associateByMax({ it.key }, { it.stamp }).values
        .sortedWith(compareBy(SyncMark::field, SyncMark::id, SyncMark::member))
    return SyncState(tracks, channels, playlists, daily, counters, marks)
}

/** The field clocks must follow their values when two local aliases become one song. */
internal fun mergeTrackFields(a: BackupTrack, b: BackupTrack, stamp: (Int, Field) -> String): BackupTrack {
    fun <T> choose(field: Field, first: T, second: T, tie: (T, T) -> T): T {
        val left = stamp(0, field)
        val right = stamp(1, field)
        return when {
            left > right -> first
            left < right -> second
            else -> tie(first, second)
        }
    }
    val metadata = maxOf(a, b, compareBy(
        { it.addedAt }, { it.channelName }, { it.durationSec }, { it.channelId },
        { it.thumbnailUrl }, { it.legacyMatchKey },
    ))
    val position = choose(POSITION, a, b) { first, second ->
        maxOf(first, second, compareBy({ it.lastPlayedAt }, { it.lastPositionMs }))
    }
    val title = choose(TITLE, a.title, b.title, ::maxOf)
    // Independent copies may have different add times. Preserve one original match key
    // even if the winning title came from the other copy or was edited before linking.
    val key = if (NavidromeId.isLegacy(a.id)) {
        minOf(a.oldSongKey(), b.oldSongKey()).takeUnless {
            it == LibraryBackup.legacyMatchKey(a.id, title, metadata.addedAt)
        }
    } else metadata.legacyMatchKey
    return metadata.copy(
        title = title,
        legacyMatchKey = key,
        favorite = choose(FAVORITE, a.favorite, b.favorite) { x, y -> x || y },
        lastPlayedAt = maxOf(a.lastPlayedAt ?: 0, b.lastPlayedAt ?: 0).takeIf { it > 0 },
        lastPositionMs = position.lastPositionMs,
    )
}

private fun <T, K> List<T>.associateByMax(key: (T) -> K, value: (T) -> String) =
    groupBy(key).mapValues { (_, versions) -> versions.maxBy(value) }
