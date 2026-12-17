package dev.ytlisten.core

import kotlin.random.Random

enum class ServerMix(val title: String, val description: String, val empty: String) {
    RANDOM("Random mix", "Across your library", "Add songs to your server to make a mix."),
    REPEAT("On repeat", "Your most played albums", "Play a few albums on your server to start this mix."),
    FRESH("Fresh finds", "Recently added albums", "Add some albums to your server to start this mix."),
    STARRED("Starred mix", "Songs you’ve starred", "Star some songs on Navidrome to start this mix."),
}

internal const val MIX_SIZE = 25

/** Deal songs from different albums in rounds, then space out artists when alternatives exist. */
internal fun sequenceMix(sources: List<List<VideoItem>>, random: Random = Random.Default): List<VideoItem> {
    val pools = sources.map { songs ->
        ArrayDeque(songs.filter { NavidromeId.isSong(it.id) }.shuffled(random))
    }.filter { it.isNotEmpty() }.shuffled(random)
    val unique = linkedMapOf<String, VideoItem>()
    while (unique.size < MIX_SIZE * 2 && pools.any { it.isNotEmpty() }) {
        for (pool in pools) pool.removeFirstOrNull()?.let { unique[it.id] = it }
    }
    val remaining = unique.values.toMutableList()
    return buildList {
        while (remaining.isNotEmpty() && size < MIX_SIZE) {
            val previous = lastOrNull()?.channelName
            val next = remaining.indexOfFirst { !it.channelName.equals(previous, ignoreCase = true) }
            add(remaining.removeAt(next.coerceAtLeast(0)))
        }
    }
}
