package dev.ytlisten.ui.playlist

import dev.ytlisten.core.Track

internal enum class PlaylistSort(val label: String) {
    ORIGINAL("Playlist order"),
    TITLE("Title"),
    CHANNEL("Channel"),
    DURATION("Duration"),
}

internal fun List<Track>.sortedForPlaylist(sort: PlaylistSort): List<Track> = when (sort) {
    PlaylistSort.ORIGINAL -> this
    PlaylistSort.TITLE -> sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
    PlaylistSort.CHANNEL -> sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.channelName })
    PlaylistSort.DURATION -> sortedWith(compareBy(nullsLast<Long>()) { it.durationSec.takeIf { duration -> duration > 0 } })
}

private val querySeparator = Regex("[\\s\\p{Z}]+")

internal fun List<Track>.findInPlaylist(query: String): List<Track> {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return this
    val terms = trimmed.split(querySeparator)
    return filter { track ->
        terms.all { track.title.contains(it, ignoreCase = true) || track.channelName.contains(it, ignoreCase = true) }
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
