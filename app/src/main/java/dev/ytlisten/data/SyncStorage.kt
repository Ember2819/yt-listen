package dev.ytlisten.data

import androidx.room.withTransaction
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Capture a consistent snapshot, then release Room before waiting for the other phone. */
internal class SyncStorage(private val engine: Engine) {
    private val db get() = engine.db

    suspend fun snapshot() = db.withTransaction { readLibrary().toSyncState() }

    suspend fun receive(remote: SyncState) {
        val deleted = db.withTransaction {
            // Playback may have continued since the handshake. Join against the latest local totals.
            val library = readLibrary()
            val joined = library.toSyncState().merge(remote)
            SyncFormat.checkFits(joined)
            apply(library, joined)
        }
        withContext(NonCancellable) {
            for (id in deleted) {
                engine.downloads.cancel(id)
                engine.storage.deleteAll(id)
                engine.resolver.invalidate(id)
            }
        }
    }

    private suspend fun readLibrary() =
        LibrarySnapshot(db.tracks().all(), db.playlists().playlists(), db.playlists().refs(), db.channels().all())

    private suspend fun LibrarySnapshot.toSyncState() =
        toSyncState(db.listening().all(), db.sync().contributions(), db.sync().marks())

    private suspend fun apply(old: LibrarySnapshot, state: SyncState): Set<String> {
        val totals = state.totals()
        val tracks = old.tracks.associateBy { it.id }
        val deleted = tracks.keys - state.tracks.map { it.id }.toSet()
        deleted.forEach { db.tracks().delete(it) }
        for (track in state.tracks) {
            val count = totals[track.id to -1L]?.plays ?: 0
            val existing = tracks[track.id]
            val updated = existing?.copy(title = track.title, favorite = track.favorite, playCount = count,
                lastPlayedAt = track.lastPlayedAt, lastPositionMs = track.lastPositionMs)
                ?: LibraryImportPlanner.importedTrack(track.copy(playCount = count))
            if (updated != existing) db.tracks().upsert(updated)
        }

        val channels = old.channels.associateBy { it.id }
        (channels.keys - state.channels.map { it.id }.toSet()).forEach { db.channels().delete(it) }
        db.channels().insertAllIgnore(state.channels.filter { it.id !in channels }.map {
            ChannelEntity(it.id, it.name, it.avatarUrl, it.addedAt, false, null, 0)
        })

        val playlists = db.playlists()
        val lists = old.playlists.associateBy { it.syncId }
        val refs = old.refs.groupBy { it.playlistId }
        (lists.keys - state.playlists.map { it.id }.toSet()).forEach { playlists.delete(lists.getValue(it).id) }
        for (list in state.playlists) {
            val existing = lists[list.id]
            val id = existing?.id ?: playlists.insert(PlaylistEntity(0, list.name, list.createdAt, list.id))
            if (existing != null && existing.name != list.name) playlists.rename(id, list.name)
            val entries = list.entries.map { PlaylistTrackRef(id, it.id, it.position) }
            if (entries != refs[id].orEmpty()) {
                playlists.clearRefs(id)
                playlists.insertRefs(entries)
            }
        }
        db.listening().clear()
        db.listening().insertAll(state.daily.map {
            val total = totals.getValue(it.id to it.day)
            ListenEntity(it.day, it.id, it.title, it.channel, total.ms, total.plays)
        })
        db.sync().clear()
        db.sync().putAll(state.counters.filter { it.writer.isNotEmpty() })
        db.sync().markAll(state.marks)
        return deleted
    }
}

internal fun LibrarySnapshot.toSyncState(
    listening: List<ListenEntity>,
    contributions: List<Contribution>,
    marks: List<SyncMark>,
): SyncState {
    val exported = LibraryBackup.fromLibrary(this, 0)
    val safe = LibraryBackup.validate(exported)
    require(safe.skippedTracks == 0)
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
            SyncPlaylist(p.syncId, LibraryBackup.playlistName(p.name), p.createdAt,
                entries[p.id].orEmpty().map { Entry(it.trackId, it.position) })
        },
        daily = listening.map {
            baseline(it.trackId, it.day, it.plays, it.listenedMs)
            Daily(it.trackId, it.day, it.title.take(1000), it.channelName.take(1000))
        },
        counters = counters,
        marks = marks,
    )
}
