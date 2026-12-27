package dev.ytlisten.ui.playlist

import dev.ytlisten.core.Track
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class PlaylistSort(val label: String) {
    ORIGINAL("Playlist order"),
    TITLE("Title"),
    CHANNEL("Channel"),
    DURATION("Duration"),
}

internal data class PlaylistTrackMetadata(
    val index: Int,
    val id: String,
    val title: String,
    val channelName: String,
    val durationSec: Long,
)

/** Keep the same sort and search inputs when only the rows' live details have changed. */
internal fun List<Track>.playlistMetadata(previous: List<PlaylistTrackMetadata> = emptyList()): List<PlaylistTrackMetadata> {
    val unchanged = size == previous.size && indices.all { index ->
        val track = this[index]
        val saved = previous[index]
        track.id == saved.id && track.title == saved.title &&
            track.channelName == saved.channelName && track.durationSec == saved.durationSec
    }
    if (unchanged) return previous

    return mapIndexed { index, track ->
        PlaylistTrackMetadata(index, track.id, track.title, track.channelName, track.durationSec)
    }
}

internal fun List<PlaylistTrackMetadata>.sortedForPlaylist(sort: PlaylistSort): List<PlaylistTrackMetadata> = when (sort) {
    PlaylistSort.ORIGINAL -> this
    PlaylistSort.TITLE -> sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
    PlaylistSort.CHANNEL -> sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.channelName })
    PlaylistSort.DURATION -> sortedWith(compareBy(nullsLast<Long>()) { it.durationSec.takeIf { duration -> duration > 0 } })
}

private val querySeparator = Regex("[\\s\\p{Z}]+")

internal suspend fun List<PlaylistTrackMetadata>.findInPlaylist(query: String): List<PlaylistTrackMetadata> {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return this
    val terms = trimmed.split(querySeparator)
    val context = currentCoroutineContext()
    return filter { track ->
        context.ensureActive()
        terms.all { track.title.contains(it, ignoreCase = true) || track.channelName.contains(it, ignoreCase = true) }
    }
}

internal fun List<PlaylistTrackMetadata>.tracksFrom(tracks: List<Track>): List<Track> =
    object : AbstractList<Track>(), RandomAccess {
        override val size: Int get() = this@tracksFrom.size
        override fun get(index: Int): Track = tracks[this@tracksFrom[index].index]
    }

internal class PlaylistTrackMatches(
    private val metadata: List<PlaylistTrackMetadata>,
    private val sort: PlaylistSort,
    private val query: String,
    private val matches: List<PlaylistTrackMetadata>,
) {
    // Positions can be reused for new progress, but only with the metadata they came from.
    fun tracksFor(
        currentMetadata: List<PlaylistTrackMetadata>,
        tracks: List<Track>,
        currentSort: PlaylistSort,
        currentQuery: String,
    ): List<Track>? = if (sort == currentSort && query == currentQuery && metadata == currentMetadata) {
        matches.tracksFrom(tracks)
    } else {
        null
    }
}

/** Restores the track beside its nearest surviving neighbours in the saved order. */
internal fun playlistRestoreIndex(originalIds: List<String>, removedIndex: Int, currentIds: List<String>): Int {
    val positions = currentIds.withIndex().associate { (index, id) -> id to index }
    for (index in removedIndex + 1 until originalIds.size) {
        positions[originalIds[index]]?.let { return it }
    }
    for (index in removedIndex - 1 downTo 0) {
        positions[originalIds[index]]?.let { return it + 1 }
    }
    return removedIndex.coerceAtMost(currentIds.size)
}
