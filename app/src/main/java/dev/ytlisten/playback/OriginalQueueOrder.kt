package dev.ytlisten.playback

/** Indices of surviving original entries. Legacy media IDs match repeated entries in queue order. */
internal fun <T> indicesInOriginalOrder(original: List<T>, queue: List<T>): List<Int> {
    val positions = mutableMapOf<T, ArrayDeque<Int>>()
    queue.forEachIndexed { index, key -> positions.getOrPut(key) { ArrayDeque() }.addLast(index) }
    return original.mapNotNull { positions[it]?.removeFirstOrNull() }
}

/** Rebase saved indices after the library drops all occurrences of any missing track. */
internal fun remapOriginalIndices(
    savedQueueIds: List<String>,
    restoredQueueIds: List<String>,
    savedOriginalIndices: List<Int>,
): List<Int>? {
    val kept = restoredQueueIds.toHashSet()
    val restoredIndices = IntArray(savedQueueIds.size) { -1 }
    var nextIndex = 0
    for ((index, id) in savedQueueIds.withIndex()) {
        if (id !in kept) continue
        if (restoredQueueIds.getOrNull(nextIndex) != id) return null
        restoredIndices[index] = nextIndex++
    }
    if (nextIndex != restoredQueueIds.size) return null

    val used = BooleanArray(savedQueueIds.size)
    return savedOriginalIndices.mapNotNull { index ->
        if (index !in used.indices || used[index]) return null
        used[index] = true
        restoredIndices[index].takeIf { it >= 0 }
    }
}
