package dev.ytlisten.data

import dev.ytlisten.core.NavidromeId
import dev.ytlisten.data.Field.*
import dev.ytlisten.data.withTransaction

/** Capture a consistent snapshot, then release Room before waiting for the other device. */
internal class SyncStorage(private val engine: Engine) {
    private val db get() = engine.db

    suspend fun snapshot() = db.withTransaction {
        val library = readLibrary()
        library.toSyncState(db.listening().all(), db.sync().contributions(), db.sync().marks().withCorrectedClock())
    }

    suspend fun receive(remote: SyncState) {
        SyncFormat.validate(remote)
        engine.library.receiveSync(remote)
    }

    /** The caller owns the queue write lock and the transaction spanning the read and write. */
    suspend fun merge(remote: SyncState, forgetStreams: suspend (Set<String>) -> Unit): Set<String> {
        val original = readLibrary()
        val history = db.listening().all()
        val contributions = db.sync().contributions()
        val journal = db.sync().marks()
        val local = original.toSyncState(history, contributions, journal.withCorrectedClock())
        val links = (local.marks.asSequence() + remote.marks.asSequence()).songLinks()
        val resolved = local.resolveLinks(links)
        // Keep stable local keys, files and queue occurrences. Apply a peer's link without issuing
        // a new SAVE, which would incorrectly overrule a newer deletion from a third device.
        val library = if (resolved.isEmpty()) original else original.copy(tracks = original.tracks.map { row ->
            val scoped = resolved[row.id] ?: return@map row
            if (row.legacyServerOrigin != null) return@map row
            val origin = checkNotNull(NavidromeId.origin(scoped))
            check(db.tracks().linkServerTrack(row.id, origin) == 1)
            row.copy(legacyServerOrigin = origin)
        })
        val peer = remote.rekey(remote.resolveLinks(links))
        val canonical = local.rekey(resolved)
        val blocked = legacySongIds(library).keys + canonical.unrelatedLegacyIds(peer)
        val joined = canonical.merge(peer.withoutUnlinkedConflicts(blocked))
        SyncFormat.checkFits(joined)
        val retained = joined.tracks.mapTo(HashSet()) { it.id }
        val deleted = library.tracks.filter { it.syncTrackId() !in retained }.mapTo(linkedSetOf()) { it.id }
        if (deleted.isNotEmpty()) forgetStreams(deleted)
        apply(library, joined, deleted, history, contributions, journal)
        return deleted
    }

    private suspend fun readLibrary() =
        LibrarySnapshot(db.tracks().all(), db.playlists().playlists(), db.playlists().refs(), db.channels().all())

    private suspend fun apply(
        old: LibrarySnapshot,
        state: SyncState,
        deleted: Set<String>,
        history: List<ListenEntity>,
        contributions: List<Contribution>,
        journal: List<SyncMark>,
    ) {
        val totals = state.totals()
        val localTracks = old.tracks.groupBy(TrackEntity::syncTrackId)
        val tracks = db.tracks()
        deleted.forEach { tracks.delete(it) }
        val canonicalToLocal = HashMap<String, String>()
        val changed = ArrayList<TrackEntity>()
        for (track in state.tracks) {
            val count = totals[track.id to -1L]?.plays ?: 0
            val existing = localTracks[track.id].orEmpty()
            canonicalToLocal[track.id] = existing.minWithOrNull(
                compareByDescending<TrackEntity> { it.downloadState == "DONE" }.thenBy { it.id },
            )?.id ?: track.id
            if (existing.isEmpty()) {
                changed += LibraryImportPlanner.importedTrack(track.copy(playCount = count))
            }
            for (row in existing) {
                val key = if (NavidromeId.isLegacy(track.id)) track.oldSongKey() else row.legacyMatchKey
                val updated = row.copy(legacyMatchKey = key, title = track.title, favorite = track.favorite, playCount = count,
                    lastPlayedAt = track.lastPlayedAt, lastPositionMs = track.lastPositionMs)
                if (updated != row) changed += updated
            }
        }

        if (changed.isNotEmpty()) tracks.upsertAll(changed)

        val channels = old.channels.associateBy { it.id }
        val retainedChannels = state.channels.mapTo(HashSet()) { it.id }
        (channels.keys - retainedChannels).forEach { db.channels().delete(it) }
        db.channels().insertAllIgnore(state.channels.filter { it.id !in channels }.map {
            ChannelEntity(it.id, it.name, it.avatarUrl, it.addedAt, false, null, 0)
        })

        val playlists = db.playlists()
        val lists = old.playlists.associateBy { it.syncId }
        val refs = old.refs.groupBy { it.playlistId }
        val aliases = legacySongIds(old)
        val retainedLists = state.playlists.mapTo(HashSet()) { it.id }
        (lists.keys - retainedLists).forEach { playlists.delete(lists.getValue(it).id) }
        for (list in state.playlists) {
            val existing = lists[list.id]
            val id = existing?.id ?: playlists.insert(PlaylistEntity(0, list.name, list.createdAt, list.id))
            if (existing != null && existing.name != list.name) playlists.rename(id, list.name)
            val current = refs[id].orEmpty()
            val knownMembers = current.associateBy { aliases[it.trackId] ?: it.trackId }
            val entries = list.entries.map {
                PlaylistTrackRef(id, knownMembers[it.id]?.trackId ?: canonicalToLocal.getValue(it.id), it.position)
            }
            if (entries != current) {
                playlists.clearRefs(id)
                playlists.insertRefs(entries)
            }
        }
        // Re-pairing an unchanged library should not rewrite thousands of rows or invalidate observers.
        val daily = state.daily.map {
            val total = totals.getValue(it.id to it.day)
            ListenEntity(it.day, it.id, it.title, it.channel, total.ms, total.plays)
        }
        if (!sameRows(history, daily)) {
            db.listening().clear()
            db.listening().putAll(daily)
        }
        val counters = state.counters.filter { it.writer.isNotEmpty() }
        if (!sameRows(contributions, counters)) {
            db.sync().clear()
            db.sync().putAll(counters)
        }
        if (!sameRows(journal, state.marks)) {
            db.sync().clearMarks()
            db.sync().markAll(state.marks)
        }
    }

    /** Both inputs are unique by primary key. The database doesn't guarantee their order. */
    private fun <T> sameRows(stored: List<T>, merged: List<T>): Boolean {
        if (stored.size != merged.size) return false
        return stored == merged || stored.toHashSet().containsAll(merged)
    }
}

/** Unlinked data cannot be applied to a raw key already bound to a specific account. */
internal fun SyncState.withoutUnlinkedConflicts(blocked: Set<String>): SyncState {
    if (blocked.isEmpty()) return this
    return copy(
        tracks = tracks.filter { it.id !in blocked },
        playlists = playlists.map { list -> list.copy(entries = list.entries.filter { it.id !in blocked }) },
        daily = daily.filter { it.id !in blocked },
        counters = counters.filter { it.id !in blocked },
        marks = marks.filterNot {
            when (it.field) {
                SAVE, DELETE, FAVORITE, POSITION, TITLE, LEGACY -> it.id in blocked
                ADD, ORDER, REMOVE -> it.member in blocked
                else -> false
            }
        },
    )
}

internal fun LibrarySnapshot.toSyncState(
    listening: List<ListenEntity>,
    contributions: List<Contribution>,
    marks: List<SyncMark>,
): SyncState {
    val exported = LibraryBackup.fromLibrary(this, 0)
    val safe = LibraryBackup.validate(exported)
    require(safe.skippedTracks == 0)
    val aliases = legacySongIds(this)
    // v3 can already contain explicitly linked rows from before the journal existed.
    // Derive a stable marker until the first merge persists it.
    val knownLinks = marks.filter { it.field == LINK }.mapTo(HashSet()) { it.id to it.member }
    val priorLinks = tracks.mapNotNull { row ->
        val scoped = aliases[row.id] ?: return@mapNotNull null
        val key = row.oldSongKey()
        if (scoped to key in knownLinks) null
        else SyncMark(LINK, scoped, key, "000000000000100000000-0000-0000-0000-000000000000")
    }
    val daily = listening.groupBy { (aliases[it.trackId] ?: it.trackId) to it.day }.map { (key, rows) ->
        val metadata = rows.maxWith(compareBy(ListenEntity::title, ListenEntity::channelName))
        metadata.copy(trackId = key.first, plays = rows.sumOf { it.plays }, listenedMs = rows.sumOf { it.listenedMs })
    }
    val parts = contributions.groupBy { it.id to it.day }
    val counters = contributions.toMutableList()
    fun baseline(id: String, day: Long, plays: Int, ms: Long) {
        val writers = parts[id to day].orEmpty()
        val legacy = Contribution(id, day, "", plays - writers.sumOf { it.plays }, ms - writers.sumOf { it.ms })
        if (legacy.plays != 0 || legacy.ms != 0L || day != -1L && writers.isEmpty()) counters += legacy
    }
    val entries = refs.groupBy { it.playlistId }
    return SyncState(
        tracks = safe.tracks.map {
            baseline(it.id, -1, it.playCount, 0)
            it.copy(playCount = 0)
        },
        channels = safe.channels.map { it.copy(autoDownload = false) },
        playlists = playlists.map { p ->
            val members = entries[p.id].orEmpty().map { Entry(aliases[it.trackId] ?: it.trackId, it.position) }
                .sortedWith(compareBy(Entry::position, Entry::id)).distinctBy { it.id }
            SyncPlaylist(p.syncId, LibraryBackup.playlistName(p.name), p.createdAt, members)
        },
        daily = daily.map {
            baseline(it.trackId, it.day, it.plays, it.listenedMs)
            Daily(it.trackId, it.day, it.title.take(1000), it.channelName.take(1000))
        },
        counters = counters,
        marks = marks.rekeyMarks(aliases) + priorLinks,
    )
}
