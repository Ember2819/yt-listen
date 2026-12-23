package dev.ytlisten.data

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

/** Join two complete replicas. Deletion clocks survive re-adds to fence off the previous generation. */
internal fun SyncState.merge(peer: SyncState): SyncState {
    val sides = listOf(this, peer)
    val clocks = sides.map { state -> state.marks.associate { it.key to it.stamp } }
    val merged = (marks + peer.marks).associateByMax({ it.key }, { it.stamp })
    fun stamp(side: Int, field: Field, id: String, member: String = "") =
        clocks[side][Key(field, id, member)].orEmpty()
    fun removed(field: Field, id: String, member: String = "") = merged[Key(field, id, member)]?.stamp
    fun live(side: Int, save: Field, delete: Field, id: String) =
        removed(delete, id)?.let { stamp(side, save, id) > it } ?: true

    val saved = sides.mapIndexed { i, s -> s.tracks.filter { live(i, SAVE, DELETE, it.id) }.associateBy { it.id } }
    val tracks = (saved[0].keys + saved[1].keys).map { id ->
        val a = saved[0][id] ?: return@map saved[1].getValue(id)
        val b = saved[1][id] ?: return@map a
        fun <T> choose(field: Field, first: T, second: T, tie: (T, T) -> T): T {
            val left = stamp(0, field, id)
            val right = stamp(1, field, id)
            return when {
                left > right -> first
                left < right -> second
                else -> tie(first, second)
            }
        }
        val metadata = maxOf(a, b, compareBy({ it.addedAt }, { it.channelName }, { it.durationSec }, { it.channelId }, { it.thumbnailUrl }))
        val position = choose(POSITION, a, b) { first, second ->
            maxOf(first, second, compareBy({ it.lastPlayedAt }, { it.lastPositionMs }))
        }
        metadata.copy(
            title = choose(TITLE, a.title, b.title, ::maxOf),
            favorite = choose(FAVORITE, a.favorite, b.favorite) { x, y -> x || y },
            lastPlayedAt = maxOf(a.lastPlayedAt ?: 0, b.lastPlayedAt ?: 0).takeIf { it > 0 },
            lastPositionMs = position.lastPositionMs,
        )
    }

    val channels = sides.flatMapIndexed { i, s -> s.channels.filter { live(i, CHANNEL, UNSAVE_CHANNEL, it.id) } }
        .groupBy { it.id }.values.map { it.maxWith(compareBy({ c -> c.addedAt }, { c -> c.name }, { c -> c.avatarUrl })) }

    val playlists = sides.flatMapIndexed { i, s ->
        s.playlists.filter { live(i, LIST, DELETE_LIST, it.id) }.map { i to it }
    }.groupBy { it.second.id }.map { (id, copies) ->
        val newest = copies.maxWith(compareBy({ stamp(it.first, NAME, id) }, { it.second.name }, { it.second.createdAt })).second
        val entries = copies.flatMap { (i, list) ->
            list.entries.filter { e ->
                val deleted = maxOf(removed(REMOVE, id, e.id).orEmpty(), removed(DELETE, e.id).orEmpty())
                e.id in saved[i] && (deleted.isEmpty() || stamp(i, ADD, id, e.id) > deleted)
            }.map { i to it }
        }.groupBy { it.second.id }.values.map { versions ->
            versions.maxWith(compareBy({ stamp(it.first, ORDER, id, it.second.id) }, { it.second.position })).second
        }.sortedWith(compareBy(Entry::position, Entry::id))
        newest.copy(entries = entries)
    }

    val clear = removed(CLEAR, "").orEmpty()
    fun current(i: Int) = stamp(i, CLEAR, "") == clear
    val daily = sides.flatMapIndexed { i, s -> if (current(i)) s.daily else emptyList() }
        .groupBy { it.id to it.day }.values.map { it.maxWith(compareBy(Daily::title, Daily::channel)) }
    val counters = sides.flatMapIndexed { i, s ->
        s.counters.filter { if (it.day == -1L) it.id in saved[i] else current(i) }
    }.groupBy { Triple(it.id, it.day, it.writer) }.values.map { parts ->
        parts.first().copy(plays = parts.maxOf { it.plays }, ms = parts.maxOf { it.ms })
    }
    return SyncState(tracks, channels, playlists, daily, counters, merged.values.toList())
}

private fun <T, K> List<T>.associateByMax(key: (T) -> K, value: (T) -> String) =
    groupBy(key).mapValues { (_, versions) -> versions.maxBy(value) }
