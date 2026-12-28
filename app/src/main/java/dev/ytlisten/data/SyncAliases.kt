package dev.ytlisten.data

import dev.ytlisten.core.NavidromeId
import dev.ytlisten.data.Field.*

/** A raw server ID alone is not an identity. Match the specific older copy across
 * title edits, including when the device that linked it has since deleted it. */
internal fun TrackEntity.oldSongKey(): String =
    legacyMatchKey ?: LibraryBackup.legacyMatchKey(id, title, addedAt)

internal fun BackupTrack.oldSongKey(): String =
    legacyMatchKey ?: LibraryBackup.legacyMatchKey(id, title, addedAt)

/** Without a stable shared key, only merge independent unlinked copies with strong
 * matching metadata. A raw server ID can be reused on an unrelated server. */
internal fun SyncState.unrelatedLegacyIds(peer: SyncState): Set<String> {
    val ours = tracks.filter { NavidromeId.isLegacy(it.id) }.associateBy { it.id }
    if (ours.isEmpty()) return emptySet()
    return peer.tracks.mapNotNullTo(HashSet()) { b ->
        val a = ours[b.id] ?: return@mapNotNullTo null
        val compatible = a.oldSongKey() == b.oldSongKey() || (
            a.title.isNotBlank() && a.title == b.title && a.durationSec > 0 && a.durationSec == b.durationSec &&
            (a.channelId == null || b.channelId == null || a.channelId == b.channelId) &&
            (a.channelName.isBlank() || b.channelName.isBlank() || a.channelName == b.channelName) &&
            (a.channelId != null && a.channelId == b.channelId || a.channelName.isNotBlank() && a.channelName == b.channelName)
        )
        b.id.takeUnless { compatible }
    }
}

internal fun Sequence<SyncMark>.songLinks(): Map<Pair<String, String>, String> =
    filter { it.field == LINK }
        .groupBy { NavidromeId.of(checkNotNull(NavidromeId.songId(it.id)))!! to it.member }
        .mapNotNull { (key, versions) ->
            // Two listeners independently chose different accounts. Neither can speak for the other.
            versions.map { it.id }.distinct().singleOrNull()?.let { key to it }
        }.toMap()

internal fun SyncState.resolveLinks(links: Map<Pair<String, String>, String>): Map<String, String> {
    if (links.isEmpty()) return emptyMap()
    val legacy = marks.filter { it.field == LEGACY }.groupBy { it.id }
        .mapValues { (_, versions) -> versions.maxBy { it.stamp }.member }.toMutableMap()
    for (row in tracks) {
        if (NavidromeId.isLegacy(row.id)) {
            legacy[row.id] = row.oldSongKey()
        }
    }
    return legacy.mapNotNull { (id, key) -> links[id to key]?.let { id to it } }.toMap()
}

internal fun List<SyncMark>.rekeyMarks(
    ids: Map<String, String>,
    saved: Set<String> = emptySet(),
    memberships: Set<Pair<String, String>> = emptySet(),
): List<SyncMark> {
    if (ids.isEmpty()) return this
    return mapNotNull { m ->
        when (m.field) {
            // A listener removed a redundant old copy while keeping the scoped one.
            // That deletion cannot remove the copy (or playlist entry) they kept.
            DELETE -> {
                val scoped = ids[m.id] ?: return@mapNotNull m
                if (scoped in saved) null else m.copy(id = scoped)
            }
            REMOVE -> {
                val scoped = ids[m.member] ?: return@mapNotNull m
                if (m.id to scoped in memberships) null else m.copy(member = scoped)
            }
            SAVE, TITLE, POSITION, FAVORITE -> ids[m.id]?.let { m.copy(id = it) } ?: m
            ADD, ORDER -> ids[m.member]?.let { m.copy(member = it) } ?: m
            LEGACY -> m.takeUnless { m.id in ids }
            else -> m
        }
    }.groupBy { Triple(it.field, it.id, it.member) }.values.map { it.maxBy(SyncMark::stamp) }
}

/** Add independent pre-link observations within one device. Only then can the
 * regular per-writer maximum merge the copies of those observations on peers. */
internal fun List<Contribution>.rekeyCounters(ids: Map<String, String>): List<Contribution> {
    if (ids.isEmpty()) return this
    return map { c -> ids[c.id]?.let { c.copy(id = it) } ?: c }
        .groupBy { Triple(it.id, it.day, it.writer) }.values.map { parts ->
            val first = parts.first()
            val plays = if (first.day == -1L && first.writer.isEmpty()) parts.maxOf { it.plays }
                else parts.sumOf { it.plays }
            first.copy(plays = plays, ms = parts.sumOf { it.ms })
        }
}

internal fun List<BackupTrack>.rekeyTracks(ids: Map<String, String>, marks: List<SyncMark>): List<BackupTrack> {
    val clocks = marks.filter { it.field == TITLE || it.field == FAVORITE || it.field == POSITION }
        .associate { (it.id to it.field) to it.stamp }
    return groupBy { ids[it.id] ?: it.id }.map { (id, rows) ->
        val first = rows.first().copy(id = id)
        if (rows.size == 1) first else mergeTrackFields(first, rows.last().copy(id = id)) { side, field ->
            clocks[rows[side].id to field].orEmpty()
        }
    }
}

internal fun SyncState.rekey(ids: Map<String, String>): SyncState {
    if (ids.isEmpty()) return this
    val saved = tracks.mapTo(HashSet()) { it.id }
    val memberships = playlists.flatMapTo(HashSet()) { p -> p.entries.map { p.id to it.id } }
    val clocks = marks.filter { it.field == ORDER || it.field == ADD }.groupBy { it.id to it.member }
        .mapValues { (_, marks) -> marks.maxOf { it.stamp } }
    return copy(
        tracks = tracks.rekeyTracks(ids, marks),
        playlists = playlists.map { list ->
            val entries = list.entries.groupBy { ids[it.id] ?: it.id }.map { (id, versions) ->
                versions.maxWith(compareBy({ clocks[list.id to it.id].orEmpty() }, { -it.position })).copy(id = id)
            }
            list.copy(entries = entries.sortedWith(compareBy(Entry::position, Entry::id)))
        },
        daily = daily.map { it.copy(id = ids[it.id] ?: it.id) }
            .groupBy { it.id to it.day }.values.map { it.maxWith(compareBy(Daily::title, Daily::channel)) },
        counters = counters.rekeyCounters(ids),
        marks = marks.rekeyMarks(ids, saved, memberships),
    )
}
