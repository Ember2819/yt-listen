package dev.ytlisten.data

import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.LibraryImportResult
import dev.ytlisten.core.NavidromeId
import dev.ytlisten.core.SoundCloudId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

class LibraryBackupTest {
    private val yt = "dQw4w9WgXcQ"
    private val yt2 = "abcdefghijk"
    private val sc = "sc.artist.some-track"
    private val nd = "nd.song123"
    private val owner = "a".repeat(32)
    private val otherOwner = "b".repeat(32)
    private val scoped = "nd.$owner~song123"
    private val otherScoped = "nd.$otherOwner~song123"
    private val channelId = "UC" + "a".repeat(22)

    private fun track(
        id: String,
        title: String = "Title $id",
        addedAt: Long = 1_000,
        favorite: Boolean = false,
        playCount: Int = 0,
        lastPlayedAt: Long? = null,
        lastPositionMs: Long = 0,
        thumbnailUrl: String? = null,
        downloadState: DownloadState = DownloadState.DONE,
        localPath: String? = "/data/user/0/dev.ytlisten/files/audio/$id.m4a",
    ) = TrackEntity(
        id = id, title = title, channelName = "Chan", channelId = channelId, durationSec = 200,
        thumbnailUrl = thumbnailUrl, localThumbPath = "/data/user/0/dev.ytlisten/files/thumbs/$id.jpg", addedAt = addedAt,
        downloadState = downloadState.name, progress = 1f, localPath = localPath, fileSizeBytes = 4_000_000,
        errorMessage = null, lastPlayedAt = lastPlayedAt, playCount = playCount, lastPositionMs = lastPositionMs,
        favorite = favorite, sourceUsed = "NewPipe", mimeType = "audio/mp4",
    )

    private fun channel(id: String = channelId, autoDownload: Boolean = true) =
        ChannelEntity(id, "Chan", "https://yt3.ggpht.com/abc=s176-c-k", 500, autoDownload, lastSeenVideoId = "zzzzzzzzzzz", lastRefreshedAt = 9)

    private val sampleLibrary = LibrarySnapshot(
        tracks = listOf(
            track(yt, title = "Renamed by me", addedAt = 3_000, favorite = true, playCount = 7, lastPlayedAt = 50_000, lastPositionMs = 61_000),
            track(sc, addedAt = 2_000, thumbnailUrl = "https://i1.sndcdn.com/artworks-abc-t500x500.jpg"),
            track(nd, addedAt = 1_000, thumbnailUrl = "https://music.example.org/rest/getCoverArt?u=me&t=tok&s=salt&id=al-1"),
        ),
        playlists = listOf(
            PlaylistEntity(1, "Mix", 100),
            PlaylistEntity(2, "Mix", 200), // same name, different playlist
            PlaylistEntity(3, "Empty", 300),
        ),
        refs = listOf(
            PlaylistTrackRef(1, nd, 0), PlaylistTrackRef(1, yt, 1),
            PlaylistTrackRef(2, sc, 5),
        ),
        channels = listOf(channel()),
    )

    private fun export(
        library: LibrarySnapshot = sampleLibrary,
        limits: LibraryBackupLimits = LibraryBackupLimits(),
    ): ByteArray = ByteArrayOutputStream().also {
        LibraryBackup.write(LibraryBackup.fromLibrary(library, 42), it, limits)
    }.toByteArray()

    private fun gzip(text: String): ByteArray =
        ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(text.toByteArray()) } }.toByteArray()

    private fun gunzip(bytes: ByteArray) = GZIPInputStream(ByteArrayInputStream(bytes)).readBytes().decodeToString()

    private fun read(bytes: ByteArray, limits: LibraryBackupLimits = LibraryBackupLimits()) =
        LibraryBackup.read(ByteArrayInputStream(bytes), limits)

    private fun assertRejected(reason: LibraryBackupException.Reason, block: () -> Unit) {
        try {
            block()
            fail("Expected $reason")
        } catch (e: LibraryBackupException) {
            assertEquals(reason, e.reason)
            assertTrue(e.message!!.isNotBlank())
        }
    }

    /** Applies a plan the way RoomLibraryRepository.importLibrary does, to an in-memory library. */
    private fun LibrarySnapshot.apply(plan: ImportPlan): LibrarySnapshot {
        val merges = plan.trackMerges.associateBy { it.id }
        val tracks = tracks.map { t ->
            merges[t.id]?.let { t.copy(favorite = it.favorite, playCount = it.playCount, lastPlayedAt = it.lastPlayedAt, lastPositionMs = it.lastPositionMs) } ?: t
        } + plan.newTracks
        var nextId = (playlists.maxOfOrNull { it.id } ?: 0) + 1
        val playlists = playlists.toMutableList()
        val refs = refs.toMutableList()
        for (p in plan.newPlaylists) {
            val id = nextId++
            playlists += PlaylistEntity(id, p.name, p.createdAt, p.syncId)
            p.trackIds.forEachIndexed { i, t -> refs += PlaylistTrackRef(id, t, i) }
        }
        for (a in plan.appends) a.trackIds.forEachIndexed { i, t -> refs += PlaylistTrackRef(a.playlistId, t, a.startPosition + i) }
        return LibrarySnapshot(tracks, playlists, refs, channels + plan.newChannels)
    }

    private fun LibrarySnapshot.import(backup: ValidBackup, origin: String? = null): Pair<LibrarySnapshot, LibraryImportResult> {
        val (plan, summary) = LibraryImportPlanner.plan(this, backup, origin)
        return apply(plan) to summary
    }

    private fun LibrarySnapshot.trackIdsOf(playlistId: Long) = refs.filter { it.playlistId == playlistId }.sortedBy { it.position }.map { it.trackId }

    private val empty = LibrarySnapshot(emptyList(), emptyList(), emptyList(), emptyList())

    // ---- format ----

    @Test fun roundTripKeepsWhatTheListenerMade() {
        val backup = read(export())
        assertEquals(0, backup.skippedTracks)
        assertEquals(listOf(yt, sc, nd), backup.tracks.map { it.id }) // newest first
        val t = backup.tracks.first()
        assertEquals("Renamed by me", t.title)
        assertEquals("Chan", t.channelName)
        assertEquals(channelId, t.channelId)
        assertEquals(200, t.durationSec)
        assertEquals(3_000, t.addedAt)
        assertTrue(t.favorite)
        assertEquals(7, t.playCount)
        assertEquals(50_000L, t.lastPlayedAt)
        assertEquals(61_000, t.lastPositionMs)

        assertEquals(listOf("Mix" to 100L, "Mix" to 200L, "Empty" to 300L), backup.playlists.map { it.name to it.createdAt })
        assertEquals(listOf(nd, yt), backup.playlists[0].trackIds)
        assertEquals(listOf(sc), backup.playlists[1].trackIds)
        assertEquals(emptyList<String>(), backup.playlists[2].trackIds)

        val c = backup.channels.single()
        assertEquals(channelId, c.id)
        assertEquals("Chan", c.name)
        assertEquals("https://yt3.ggpht.com/abc=s176-c-k", c.avatarUrl)
        assertEquals(500, c.addedAt)
        assertTrue(c.autoDownload)
    }

    @Test fun fileIsGzipJsonWithHeader() {
        val bytes = export()
        assertEquals(0x1f, bytes[0].toInt() and 0xff)
        assertEquals(0x8b, bytes[1].toInt() and 0xff)
        val text = gunzip(bytes)
        assertTrue(text.startsWith("{\"format\":\"dev.ytlisten.library\",\"version\":1,"))
    }

    @Test fun leavesOutDeviceAndServerDetails() {
        val text = gunzip(export())
        for (secret in listOf("/data/user", "localPath", "localThumbPath", "downloadState", "fileSize", "sourceUsed", "mimeType",
            "music.example.org", "getCoverArt", "tok", "salt", "lastSeenVideoId", "zzzzzzzzzzz", "lastRefreshedAt")) {
            assertFalse("Backup contains $secret", text.contains(secret))
        }
        val backup = read(export())
        assertNull("YouTube thumbnails are rebuilt from the id", backup.tracks.first { it.id == yt }.thumbnailUrl)
        assertEquals("https://i1.sndcdn.com/artworks-abc-t500x500.jpg", backup.tracks.first { it.id == sc }.thumbnailUrl)
        assertNull(backup.tracks.first { it.id == nd }.thumbnailUrl)
    }

    @Test fun onlyPlainPublicImageLinksSurvive() {
        assertEquals("https://i1.sndcdn.com/a.jpg", LibraryBackup.publicImage("https://i1.sndcdn.com/a.jpg"))
        assertNull(LibraryBackup.publicImage("http://i1.sndcdn.com/a.jpg"))
        assertNull(LibraryBackup.publicImage("https://i1.sndcdn.com/a.jpg?sig=1"))
        assertNull(LibraryBackup.publicImage("https://user:pw@i1.sndcdn.com/a.jpg"))
        assertNull(LibraryBackup.publicImage("https://i1.sndcdn.com:8443/a.jpg"))
        assertNull(LibraryBackup.publicImage("https://evilsndcdn.com/a.jpg"))
        assertNull(LibraryBackup.publicImage("https://my.server/rest/getCoverArt"))
        assertNull(LibraryBackup.publicImage("not a url"))
        assertNull(LibraryBackup.exportedThumbnail(nd, "https://i1.sndcdn.com/a.jpg"))
    }

    @Test fun exportScopesKnownLegacySongsAndCoalescesSameOwnerAliases() {
        val legacy = track(nd, addedAt = 3, favorite = true, playCount = 9, lastPlayedAt = 20, lastPositionMs = 400,
            thumbnailUrl = "https://private.example/rest/getCoverArt?u=private-user&t=private-token&s=private-salt")
            .copy(legacyServerOrigin = owner)
        val source = empty.copy(
            tracks = listOf(legacy, track(scoped, addedAt = 2, playCount = 2, lastPlayedAt = 30, lastPositionMs = 600),
                track(otherScoped, addedAt = 1)),
            playlists = listOf(PlaylistEntity(1, "Mixed", 100), PlaylistEntity(2, "Legacy", 200)),
            refs = listOf(
                PlaylistTrackRef(1, nd, 0), PlaylistTrackRef(1, otherScoped, 1), PlaylistTrackRef(1, scoped, 2),
                PlaylistTrackRef(2, nd, 0),
            ),
        )

        val bytes = export(source)
        val text = gunzip(bytes)
        assertTrue(text.startsWith("{\"format\":\"dev.ytlisten.library\",\"version\":1,"))
        for (secret in listOf("private.example", "private-user", "private-token", "private-salt", "getCoverArt")) {
            assertFalse("Backup contains $secret", text.contains(secret))
        }
        val backup = read(bytes)
        assertEquals(listOf(scoped, otherScoped), backup.tracks.map { it.id })
        assertEquals(listOf(listOf(scoped, otherScoped), listOf(scoped)), backup.playlists.map { it.trackIds })
        val song = backup.tracks.first()
        assertTrue(song.favorite)
        assertEquals(9, song.playCount)
        assertEquals(30L, song.lastPlayedAt)
        assertEquals(600L, song.lastPositionMs)
        assertNull(song.thumbnailUrl)
    }

    @Test fun sameOwnerReimportKeepsLegacyDownloadAndExistingPlaylistRefs() {
        val legacy = track(nd, title = "Local title", playCount = 3, lastPlayedAt = 30, lastPositionMs = 600)
            .copy(legacyServerOrigin = owner)
        val local = empty.copy(
            tracks = listOf(legacy, track(scoped)),
            playlists = listOf(PlaylistEntity(1, "Legacy", 100), PlaylistEntity(2, "Scoped", 200)),
            refs = listOf(PlaylistTrackRef(1, nd, 0), PlaylistTrackRef(2, scoped, 0)),
        )
        val source = local.copy(
            tracks = listOf(track(nd, favorite = true, playCount = 7, lastPlayedAt = 20, lastPositionMs = 400)
                .copy(legacyServerOrigin = owner)),
            playlists = local.playlists + PlaylistEntity(3, "New", 300),
            refs = (1L..3L).map { PlaylistTrackRef(it, nd, 0) },
        )
        val backup = read(export(source))

        val (merged, summary) = local.import(backup)
        assertEquals(LibraryImportResult(0, 1, 0, 1, tracksUpdated = 1), summary)
        assertEquals(listOf(legacy.copy(favorite = true, playCount = 7), local.tracks[1]), merged.tracks)
        assertEquals(local.refs + PlaylistTrackRef(3, nd, 0), merged.refs)
        assertEquals(LibraryImportResult(0, 0, 0, 0), merged.import(backup).second)
    }

    @Test fun scopedBackupKeepsLegacyRowsWithDifferentOrUnknownOwnersSeparate() {
        fun libraryFor(origin: String?) = sampleLibrary.copy(tracks = sampleLibrary.tracks.map {
            if (it.id == nd) it.copy(legacyServerOrigin = origin) else it
        })
        val backup = read(export(libraryFor(owner)))
        for (localOwner in listOf(otherOwner, null)) {
            val (merged, summary) = libraryFor(localOwner).import(backup)
            assertEquals(LibraryImportResult(1, 0, 0, 0, playlistsUpdated = 1, serverTracksAdded = 1), summary)
            assertEquals(setOf(yt, sc, nd, scoped), merged.tracks.map { it.id }.toSet())
            assertEquals(listOf(nd, yt, scoped), merged.trackIdsOf(1))
            assertEquals(LibraryImportResult(0, 0, 0, 0), merged.import(backup).second)
        }
    }

    @Test fun mixedOlderBackupMatchesExistingLegacyRowOnceAndMergesBothAliases() {
        val source = empty.copy(
            tracks = listOf(track(nd, favorite = true, playCount = 8), track(scoped, lastPlayedAt = 50, lastPositionMs = 500)),
            playlists = listOf(PlaylistEntity(1, "Mixed", 100)),
            refs = listOf(PlaylistTrackRef(1, scoped, 0), PlaylistTrackRef(1, nd, 1)),
        )
        val local = empty.copy(tracks = listOf(track(nd).copy(legacyServerOrigin = owner)))
        val backup = read(export(source))

        val (merged, summary) = local.import(backup, owner)
        assertEquals(LibraryImportResult(0, 1, 0, 1, tracksUpdated = 1), summary)
        assertEquals(track(nd, favorite = true, playCount = 8, lastPlayedAt = 50, lastPositionMs = 500)
            .copy(legacyServerOrigin = owner), merged.tracks.single())
        assertEquals(listOf(nd), merged.trackIdsOf(1))
        assertEquals(LibraryImportResult(0, 0, 0, 0), merged.import(backup).second)
    }

    @Test fun mixedOlderBackupKeepsUnownedSongAndScopedSongOnRepeatedImport() {
        val source = empty.copy(
            tracks = listOf(track(nd), track(scoped)),
            playlists = listOf(PlaylistEntity(1, "Mixed", 100)),
            refs = listOf(PlaylistTrackRef(1, nd, 0), PlaylistTrackRef(1, scoped, 1)),
        )
        val backup = read(export(source))

        val (restored, summary) = empty.import(backup)
        assertEquals(LibraryImportResult(2, 1, 0, 0, serverTracksAdded = 2), summary)
        assertEquals(setOf(nd, scoped), restored.tracks.map { it.id }.toSet())
        assertEquals(listOf(nd, scoped), restored.trackIdsOf(1))
        assertEquals(LibraryImportResult(0, 0, 0, 0), restored.import(backup).second)
    }

    @Test fun exportKeepsTheOriginalOwnerOfEachOlderSong() {
        val ids = listOf(nd, "nd.track2", "nd.track3")
        val source = empty.copy(
            tracks = listOf(track(nd).copy(legacyServerOrigin = owner),
                track(ids[1]).copy(legacyServerOrigin = otherOwner), track(ids[2])),
            playlists = listOf(PlaylistEntity(1, "Server mix", 200)),
            refs = ids.mapIndexed { index, id -> PlaylistTrackRef(1, id, index) },
        )
        val backup = read(export(source))
        val expected = listOf(scoped, "nd.$otherOwner~track2", "nd.track3")
        assertEquals(expected.toSet(), backup.tracks.map { it.id }.toSet())
        assertEquals(expected, backup.playlists.single().trackIds)
        assertEquals(LibraryImportResult(0, 0, 0, 0), source.import(backup).second)
    }

    @Test fun olderBackupUsesTheConfirmedAccountEvenWhenRawIdsCollide() {
        val existing = track(nd, title = "On A").copy(legacyServerOrigin = owner)
        val second = track("nd.track2").copy(legacyServerOrigin = otherOwner)
        val local = empty.copy(tracks = listOf(existing, second))
        val old = ValidBackup(
            listOf(BackupTrack(nd, title = "On B", favorite = true), BackupTrack("nd.track2"), BackupTrack(scoped)),
            listOf(BackupPlaylist("Backup", 99, listOf(nd, "nd.track2", scoped))), emptyList(),
        )
        assertRejected(LibraryBackupException.Reason.SERVER_ACCOUNT) { local.import(old) }
        val (merged, summary) = local.import(old, otherOwner)
        assertEquals(LibraryImportResult(1, 1, 0, 1, serverTracksAdded = 1), summary)
        assertEquals(listOf(existing, second), merged.tracks.take(2))
        assertEquals(otherScoped, merged.tracks.last().id)
        assertEquals("On B", merged.tracks.last().title)
        assertEquals(listOf(otherScoped, "nd.track2", nd), merged.trackIdsOf(1))
        assertEquals(LibraryImportResult(0, 0, 0, 0), merged.import(old, otherOwner).second)
        assertEquals(LibraryImportResult(0, 0, 0, 0), merged.import(read(export(merged))).second)
    }

    @Test fun unlinkedOlderBackupsWithTheSameIdRejectConflictingMetadata() {
        val id = "nd.42"
        fun oldBackup(playlist: String, song: TrackEntity) = read(export(empty.copy(
            tracks = listOf(song),
            playlists = listOf(PlaylistEntity(1, playlist, 100)),
            refs = listOf(PlaylistTrackRef(1, id, 0)),
        )))
        val first = oldBackup("First account", track(id, title = "First song"))
        val second = oldBackup("Second account", track(id, title = "Second song", favorite = true, playCount = 5))
        val (restored, _) = empty.import(first)

        assertRejected(LibraryBackupException.Reason.SERVER_ACCOUNT) { restored.import(second) }
        val (merged, _) = restored.import(second, otherOwner)
        val secondId = "nd.$otherOwner~42"
        assertEquals(listOf(id, secondId), merged.tracks.map { it.id })
        assertEquals(restored.tracks.single(), merged.tracks.first())
        assertTrue(merged.tracks.last().favorite)
        assertEquals(5, merged.tracks.last().playCount)
        assertEquals(listOf(id), merged.trackIdsOf(1))
        assertEquals(listOf(secondId), merged.trackIdsOf(2))
        assertEquals(merged, merged.import(first).first)
        assertEquals(merged, merged.import(second).first)
    }

    @Test fun rawIdAndAddTimeAloneCannotMoveAPlaylistOrHistoryToAnotherAccount() {
        val onA = track(scoped, title = "Song from A", addedAt = 9_000)
        val onB = track(nd, title = "Song from B", addedAt = 9_000, favorite = true, playCount = 3)
            .copy(channelName = "", channelId = null, durationSec = -1)
        val old = read(export(empty.copy(
            tracks = listOf(onB),
            playlists = listOf(PlaylistEntity(1, "B mix", 60)),
            refs = listOf(PlaylistTrackRef(1, nd, 0)),
        )))
        val local = empty.copy(tracks = listOf(onA))
        val restored = local.import(old, otherOwner).first

        assertEquals(onA, restored.tracks.first())
        assertEquals(otherScoped, restored.tracks.last().id)
        assertTrue(restored.tracks.last().favorite)
        assertEquals(3, restored.tracks.last().playCount)
        assertEquals(listOf(otherScoped), restored.trackIdsOf(1))
        assertEquals(restored, restored.import(old).first)
    }

    @Test fun reimportRecognizesTheOriginalTitleOfARenamedUnlinkedSong() {
        val old = read(export(empty.copy(
            tracks = listOf(track(nd, title = "From the original backup")),
            playlists = listOf(PlaylistEntity(1, "Original mix", 60)),
            refs = listOf(PlaylistTrackRef(1, nd, 0)),
        )))
        val first = empty.import(old).first
        val renamed = first.copy(tracks = listOf(first.tracks.single().copy(title = "Local name")))

        assertEquals(renamed, renamed.import(old).first)
        assertEquals(renamed, renamed.import(old, owner).first)
        val other = old.copy(tracks = listOf(old.tracks.single().copy(title = "Unrelated", favorite = true)))
        assertRejected(LibraryBackupException.Reason.SERVER_ACCOUNT) { renamed.import(other) }
        val exported = gunzip(export(renamed))
        assertFalse(exported.contains("From the original backup"))
        assertTrue(exported.contains("Local name"))
    }

    @Test fun anIntermediateExportKeepsTheSameUnlinkedSongAcrossRenamesAndDevices() {
        val first = read(export(empty.copy(tracks = listOf(track(nd, title = "Initial")))))
        val imported = empty.import(first).first
        val renamed = imported.copy(tracks = listOf(imported.tracks.single().copy(title = "Second")))
        val middle = read(export(renamed))
        val renamedAgain = renamed.copy(tracks = listOf(renamed.tracks.single().copy(title = "Third")))
        val last = read(export(renamedAgain))

        assertEquals(renamedAgain, renamedAgain.import(middle).first)
        val otherDevice = empty.import(middle).first
        assertEquals(otherDevice, otherDevice.import(first).first)
        assertEquals(otherDevice, otherDevice.import(last).first)
        assertTrue(otherDevice.tracks.single().toTrack().needsServerLink)
        assertEquals("Second", otherDevice.tracks.single().title)
        assertFalse(gunzip(export(renamedAgain)).contains("Initial"))
    }

    @Test fun reimportAfterRestoringARenamedScopedSongKeepsOneTrackAndPlaylistEntry() {
        val old = read(backupJson(
            tracks = """[{"id":"$nd","title":"Original","channelName":"Artist","durationSec":180,"addedAt":1000,"favorite":true,"playCount":7}]""",
            playlists = """[{"name":"Mix","createdAt":2000,"trackIds":["$nd"]}]""",
        ))
        val firstDevice = empty.import(old, owner).first
        val renamed = firstDevice.copy(tracks = listOf(firstDevice.tracks.single().copy(
            title = "Local name", favorite = false, playCount = 0,
        )))
        val bytes = export(renamed)
        assertFalse(gunzip(bytes).contains("Original"))
        val exported = read(bytes)
        assertEquals(scoped, exported.tracks.single().id)
        assertEquals(firstDevice.tracks.single().legacyMatchKey, exported.tracks.single().legacyMatchKey)

        val secondDevice = empty.import(exported).first
        for (selected in listOf(null, otherOwner)) {
            val (merged, summary) = secondDevice.import(old, selected)
            assertEquals(LibraryImportResult(0, 0, 0, 1, tracksUpdated = 1), summary)
            assertEquals(secondDevice.tracks.single().copy(favorite = true, playCount = 7), merged.tracks.single())
            assertEquals(listOf(scoped), merged.trackIdsOf(1))
        }

        val ambiguous = secondDevice.copy(tracks = secondDevice.tracks + secondDevice.tracks.single().copy(id = otherScoped))
        val (unlinked, summary) = ambiguous.import(old)
        assertEquals(1, summary.tracksAdded)
        assertEquals(ambiguous.tracks, unlinked.tracks.dropLast(1))
        assertTrue(unlinked.tracks.last().toTrack().needsServerLink)
    }

    @Test fun repeatedEditsOfAMigratedSongStillMatchThePreUpgradeBackup() {
        val original = track(nd, title = "Original")
        val old = read(export(empty.copy(tracks = listOf(original))))
        val migrated = original.copy(
            title = "Edited again after updating",
            legacyServerOrigin = owner,
            legacyMatchKey = LibraryBackup.legacyMatchKey(nd, "Edited before updating", original.addedAt),
        )
        val local = empty.copy(tracks = listOf(migrated))
        assertEquals(local, local.import(old).first)
        assertEquals(local, local.import(old, otherOwner).first)
    }

    @Test fun aLaterBackupMayHaveMoreMetadataThanTheImportedSong() {
        val original = track(nd, title = "Home recording")
        val playlist = empty.copy(
            tracks = listOf(original.copy(durationSec = -1, channelName = "", channelId = null)),
            playlists = listOf(PlaylistEntity(1, "Same playlist", 600)),
            refs = listOf(PlaylistTrackRef(1, nd, 0)),
        )
        val later = read(export(playlist.copy(tracks = listOf(original.copy(favorite = true, playCount = 8)))))
        for (origin in listOf(null, owner)) {
            val first = empty.import(read(export(playlist)), origin).first
            val (merged, summary) = first.import(later)
            assertEquals(LibraryImportResult(0, 0, 0, 1, tracksUpdated = 1), summary)
            assertEquals(first.refs, merged.refs)
            assertEquals(first.tracks.single().copy(favorite = true, playCount = 8), merged.tracks.single())
        }
    }

    @Test fun matchingKeyCannotOverrideContradictorySongDataOrGrantAccess() {
        val saved = empty.copy(tracks = listOf(track(nd, title = "Original")))
        val backup = read(export(saved))
        val imported = empty.import(backup).first
        val key = requireNotNull(imported.tracks.single().legacyMatchKey)
        val conflict = backup.copy(tracks = listOf(backup.tracks.single().copy(
            title = "Other", durationSec = 300, legacyMatchKey = key,
        )))
        assertRejected(LibraryBackupException.Reason.SERVER_ACCOUNT) { imported.import(conflict) }
        val other = empty.import(conflict).first.tracks.single()
        assertTrue(other.toTrack().needsServerLink)
        assertNull(other.legacyServerOrigin)
    }

    @Test fun aScopedMatchKeyCannotMoveConflictingSongDataBetweenAccounts() {
        val saved = empty.copy(tracks = listOf(track(nd, title = "Original")))
        val old = read(export(saved))
        val linked = empty.import(old, owner).first.tracks.single()
        val renamed = linked.copy(title = "Local name")
        val restored = empty.import(read(export(empty.copy(tracks = listOf(renamed))))).first
        val incoming = old.tracks.single().copy(title = "Other account song", favorite = true, legacyMatchKey = linked.legacyMatchKey)
        for (conflict in listOf(
            incoming.copy(channelName = "Other artist"),
            incoming.copy(channelId = "otherArtistId"),
            incoming.copy(durationSec = 300),
            incoming.copy(addedAt = 2_000),
        )) {
            val backup = old.copy(tracks = listOf(conflict), playlists = listOf(BackupPlaylist("Other mix", 99, listOf(nd))))
            for ((selected, expectedId) in listOf(null to nd, otherOwner to otherScoped)) {
                val (merged, summary) = restored.import(backup, selected)
                assertEquals(1, summary.tracksAdded)
                assertEquals(restored.tracks.single(), merged.tracks.first())
                assertEquals(expectedId, merged.tracks.last().id)
                assertEquals(listOf(expectedId), merged.trackIdsOf(1))
            }
        }
    }

    @Test fun reimportMatchesAConfirmedSongWhoseOlderSourceDownloadFilledTheTitle() {
        val original = track(nd, title = nd).copy(channelName = "Artist", channelId = null)
        val source = empty.copy(
            tracks = listOf(original),
            playlists = listOf(PlaylistEntity(1, "Mix", 100)),
            refs = listOf(PlaylistTrackRef(1, nd, 0)),
        )
        val older = read(export(source))
        val downloaded = original.copy(title = "Server title", favorite = true, playCount = 7)
        val newer = read(export(source.copy(tracks = listOf(downloaded))))
        val restored = empty.import(older, owner).first

        val (merged, summary) = restored.import(newer)
        assertEquals(LibraryImportResult(0, 0, 0, 1, tracksUpdated = 1), summary)
        assertEquals(restored.tracks.single().copy(favorite = true, playCount = 7), merged.tracks.single())
        assertEquals(restored.refs, merged.refs)
        assertRejected(LibraryBackupException.Reason.SERVER_ACCOUNT) { empty.import(older).first.import(newer) }
        for (other in listOf(downloaded.copy(channelName = "Other artist"), downloaded.copy(durationSec = -1))) {
            val backup = read(export(source.copy(tracks = listOf(other))))
            val separate = restored.import(backup, otherOwner).first
            assertEquals(restored.tracks.single(), separate.tracks.first())
            assertEquals(listOf(scoped, otherScoped), separate.trackIdsOf(1))
        }
    }

    @Test fun reimportMatchesAMigratedArtistNameAtTheBackupTextLimit() {
        val longArtist = "A".repeat(1_001)
        val original = track(nd, title = "Server title", playCount = 7).copy(channelName = longArtist, channelId = null)
        val old = read(export(empty.copy(tracks = listOf(original))))
        assertEquals(longArtist.take(1_000), old.tracks.single().channelName)
        val migrated = original.copy(
            playCount = 0, legacyServerOrigin = owner,
            legacyMatchKey = LibraryBackup.legacyMatchKey(nd, original.title, original.addedAt),
        )
        val local = empty.copy(tracks = listOf(migrated))

        val (merged, summary) = local.import(old)
        assertEquals(LibraryImportResult(0, 0, 0, 0, tracksUpdated = 1), summary)
        assertEquals(migrated.copy(playCount = 7), merged.tracks.single())
        val other = old.copy(tracks = listOf(old.tracks.single().copy(channelName = "B" + longArtist.take(999))))
        assertRejected(LibraryBackupException.Reason.SERVER_ACCOUNT) { local.import(other) }
    }

    @Test fun reimportSignedOutMatchesDownloadedMetadataAndKeepsLocalTitle() {
        val unrelated = track(nd, title = "Other account song", addedAt = 500)
        for (title in listOf("", nd, "Original title")) {
            val old = read(export(empty.copy(
                tracks = listOf(track(nd, title = title).copy(channelName = "", channelId = null, durationSec = -1)),
                playlists = listOf(PlaylistEntity(1, "Old mix", 100)),
                refs = listOf(PlaylistTrackRef(1, nd, 0)),
            )))
            val (restored, _) = empty.import(old, owner)
            val filled = restored.tracks.single().copy(
                title = "Renamed locally", channelName = "Artist", channelId = channelId, durationSec = 200,
                downloadState = DownloadState.DONE.name, localPath = "/downloads/song.m4a",
            )
            val updatedBackup = old.copy(tracks = listOf(old.tracks.single().copy(favorite = true, playCount = 5)))

            for (otherTracks in listOf(emptyList(), listOf(unrelated))) {
                val local = restored.copy(tracks = otherTracks + filled)
                val (merged, summary) = local.import(updatedBackup)
                assertEquals(LibraryImportResult(0, 0, 0, 1, tracksUpdated = 1), summary)
                assertEquals(otherTracks + filled.copy(favorite = true, playCount = 5), merged.tracks)
                assertEquals(restored.refs, merged.refs)
                assertEquals(merged, merged.import(updatedBackup, otherOwner).first)
            }
        }
    }

    @Test fun olderBackupMergesIntoTheMatchedScopedRowEvenWhenARawAliasExists() {
        val legacy = track(nd, title = "Raw copy", addedAt = 900).copy(legacyServerOrigin = owner)
        val song = track(scoped, title = "Local title")
        val old = read(export(empty.copy(
            tracks = listOf(track(nd, title = "Old title", favorite = true, playCount = 5, lastPlayedAt = 50, lastPositionMs = 500)),
            playlists = listOf(PlaylistEntity(1, "Old mix", 100), PlaylistEntity(2, "New mix", 200)),
            refs = listOf(PlaylistTrackRef(1, nd, 0), PlaylistTrackRef(2, nd, 0)),
        )))
        val local = empty.copy(
            tracks = listOf(legacy, song),
            playlists = listOf(PlaylistEntity(1, "Old mix", 100)),
            refs = listOf(PlaylistTrackRef(1, scoped, 0)),
        )

        val (merged, summary) = local.import(old)
        assertEquals(LibraryImportResult(0, 1, 0, 1, tracksUpdated = 1), summary)
        assertEquals(listOf(legacy, song.copy(favorite = true, playCount = 5, lastPlayedAt = 50, lastPositionMs = 500)), merged.tracks)
        assertEquals(local.refs + PlaylistTrackRef(2, scoped, 0), merged.refs)
        for (selected in listOf(owner, otherOwner, null)) {
            assertEquals(merged to LibraryImportResult(0, 0, 0, 0), merged.import(old, selected))
        }
    }

    @Test fun linkedAliasesSharePlaylistMembershipButUpdateOnlyTheMatchingHistory() {
        val legacy = track(nd, addedAt = 888).copy(legacyServerOrigin = owner)
        val scopedSong = track(scoped, title = "Matched song")
        val local = empty.copy(
            tracks = listOf(legacy, scopedSong),
            playlists = listOf(PlaylistEntity(1, "Mixtape", 100)),
            refs = listOf(PlaylistTrackRef(1, nd, 0)),
        )
        val old = read(export(local.copy(tracks = listOf(track(nd, title = "Matched song", playCount = 5)))))
        val (merged, summary) = local.import(old)
        assertEquals(LibraryImportResult(0, 0, 0, 0, tracksUpdated = 1), summary)
        assertEquals(local.refs, merged.refs)
        assertEquals(listOf(legacy, scopedSong.copy(playCount = 5)), merged.tracks)
    }

    @Test fun reimportingAnOldMixedAccountPlaylistReusesEachUpgradedRow() {
        val b = "nd.song456"
        val before = empty.copy(
            tracks = listOf(track(nd, addedAt = 1_000), track(b, addedAt = 2_000)),
            playlists = listOf(PlaylistEntity(1, "Mix", 300)),
            refs = listOf(PlaylistTrackRef(1, nd, 0), PlaylistTrackRef(1, b, 1)),
        )
        val old = read(export(before))
        val migrated = before.copy(tracks = listOf(
            before.tracks[0].copy(legacyServerOrigin = owner),
            before.tracks[1].copy(legacyServerOrigin = otherOwner, title = "Edited locally"),
        ))
        for (selected in listOf(null, owner, otherOwner)) {
            val (merged, summary) = migrated.import(old, selected)
            assertEquals(LibraryImportResult(0, 0, 0, 0), summary)
            assertEquals(migrated, merged)
        }
    }

    @Test fun repeatedOldImportDoesNotDuplicateSongsAcrossSignIns() {
        val old = read(export())
        for (initial in listOf(null, owner)) {
            val (first, _) = empty.import(old, initial)
            for (selected in listOf(null, owner, otherOwner)) {
                val (again, summary) = first.import(old, selected)
                assertEquals(LibraryImportResult(0, 0, 0, 0), summary)
                assertEquals(first, again)
                assertEquals(listOf(if (initial == null) nd else scoped, yt), again.trackIdsOf(1))
            }
        }
    }

    @Test fun matchingMetadataAloneDoesNotJoinSongsSavedAtDifferentTimes() {
        val old = read(export(empty.copy(tracks = listOf(track(nd, addedAt = 800)))))
        val local = empty.copy(tracks = listOf(track(nd, addedAt = 900).copy(legacyServerOrigin = owner)))
        val (merged, summary) = local.import(old, otherOwner)
        assertEquals(1, summary.tracksAdded)
        assertEquals(listOf(nd, otherScoped), merged.tracks.map { it.id })
        assertEquals(LibraryImportResult(0, 0, 0, 0), merged.import(old).second)
    }

    @Test fun equallyPlausibleScopedCopiesAreNeverPickedByIterationOrder() {
        val old = read(export(empty.copy(tracks = listOf(track(nd)))))
        val copies = listOf(track(scoped), track(otherScoped))
        for (order in listOf(copies, copies.reversed())) {
            val local = empty.copy(tracks = order)
            val (merged, summary) = local.import(old)
            assertEquals(1, summary.tracksAdded)
            assertEquals(nd, merged.tracks.last().id)
            assertTrue(merged.tracks.last().toTrack().needsServerLink)
            assertEquals(LibraryImportResult(0, 0, 0, 0), merged.import(old).second)
        }
    }

    @Test fun equallyPlausibleScopedCopiesCannotFallBackToAnUnrelatedRawRow() {
        val old = read(export(empty.copy(tracks = listOf(track(nd, favorite = true)))))
        val raw = track(nd, addedAt = 900)
        val copies = listOf(track(scoped), track(otherScoped))
        for (order in listOf(copies, copies.reversed())) {
            val local = empty.copy(tracks = listOf(raw) + order)
            assertRejected(LibraryBackupException.Reason.SERVER_ACCOUNT) { local.import(old) }
            val (merged, _) = local.import(old, owner)
            assertEquals(raw, merged.tracks.first())
            assertTrue(merged.tracks.single { it.id == scoped }.favorite)
            assertFalse(merged.tracks.single { it.id == otherScoped }.favorite)
        }
    }

    @Test fun streamsAreLeftOpen() {
        var outClosed = false
        val out = object : FilterOutputStream(ByteArrayOutputStream()) {
            override fun close() { outClosed = true }
        }
        LibraryBackup.write(LibraryBackup.fromLibrary(sampleLibrary, 1), out)
        assertFalse(outClosed)

        var inClosed = false
        val input = object : FilterInputStream(ByteArrayInputStream(export())) {
            override fun close() { inClosed = true }
        }
        LibraryBackup.read(input)
        assertFalse(inClosed)
    }

    // ---- validation ----

    @Test fun rejectsFilesThatArentBackups() {
        assertRejected(LibraryBackupException.Reason.NOT_A_BACKUP) { read(ByteArray(0)) }
        assertRejected(LibraryBackupException.Reason.NOT_A_BACKUP) { read("{\"format\":\"dev.ytlisten.library\"}".toByteArray()) }
        assertRejected(LibraryBackupException.Reason.NOT_A_BACKUP) { read(gzip("hello")) }
        assertRejected(LibraryBackupException.Reason.NOT_A_BACKUP) { read(gzip("{\"format\":\"something.else\",\"version\":1}")) }
        assertRejected(LibraryBackupException.Reason.NOT_A_BACKUP) { read(gzip("[1,2,3]")) }
    }

    @Test fun reportsNewerVersionsEvenWhenTheirShapeChanged() {
        assertRejected(LibraryBackupException.Reason.UNSUPPORTED_VERSION) {
            read(gzip("{\"format\":\"dev.ytlisten.library\",\"version\":2,\"tracks\":{\"new\":\"shape\"}}"))
        }
        assertRejected(LibraryBackupException.Reason.INVALID) { read(gzip("{\"format\":\"dev.ytlisten.library\",\"version\":0}")) }
        assertRejected(LibraryBackupException.Reason.INVALID) { read(gzip("{\"format\":\"dev.ytlisten.library\"}")) }
    }

    @Test fun rejectsTruncatedAndCorruptFiles() {
        val bytes = export()
        assertRejected(LibraryBackupException.Reason.INVALID) { read(bytes.copyOf(bytes.size - 12)) }
        val corrupt = bytes.copyOf().also { for (i in 20 until it.size - 8) it[i] = (it[i].toInt() xor 0x5a).toByte() }
        assertRejected(LibraryBackupException.Reason.INVALID) { read(corrupt) }
        assertRejected(LibraryBackupException.Reason.INVALID) {
            read(gzip("{\"format\":\"dev.ytlisten.library\",\"version\":1,\"tracks\":[{\"title\":\"no id\"}]}"))
        }
        assertRejected(LibraryBackupException.Reason.INVALID) {
            read(gzip("{\"format\":\"dev.ytlisten.library\",\"version\":1,\"tracks\":[{\"id\":\"$yt\",\"playCount\":\"lots\"}]}"))
        }
    }

    @Test fun boundsDecompression() {
        // A small file that inflates far past the limit (a "zip bomb").
        val bomb = gzip("{\"format\":\"dev.ytlisten.library\",\"version\":1,\"pad\":\"" + " ".repeat(5_000_000) + "\"}")
        assertTrue(bomb.size < 50_000)
        assertRejected(LibraryBackupException.Reason.TOO_LARGE) { read(bomb, LibraryBackupLimits(maxJsonBytes = 1_000_000)) }
        // And a compressed file bigger than allowed.
        val big = export()
        assertRejected(LibraryBackupException.Reason.TOO_LARGE) { read(big, LibraryBackupLimits(maxCompressedBytes = big.size - 1L)) }
        read(big, LibraryBackupLimits(maxCompressedBytes = big.size.toLong())) // exactly at the limit is fine
    }

    @Test fun boundsCounts() {
        assertRejected(LibraryBackupException.Reason.TOO_LARGE) { read(export(), LibraryBackupLimits(maxTracks = 2)) }
        assertRejected(LibraryBackupException.Reason.TOO_LARGE) { read(export(), LibraryBackupLimits(maxPlaylists = 2)) }
        assertRejected(LibraryBackupException.Reason.TOO_LARGE) { read(export(), LibraryBackupLimits(maxPlaylistEntries = 2)) }
        assertRejected(LibraryBackupException.Reason.TOO_LARGE) { read(export(), LibraryBackupLimits(maxChannels = 0)) }
        // Export refuses to write what import would refuse to read.
        assertRejected(LibraryBackupException.Reason.TOO_LARGE) { export(limits = LibraryBackupLimits(maxCompressedBytes = 32)) }
        assertRejected(LibraryBackupException.Reason.TOO_LARGE) { export(limits = LibraryBackupLimits(maxTracks = 2)) }
        assertRejected(LibraryBackupException.Reason.TOO_LARGE) { export(limits = LibraryBackupLimits(maxJsonBytes = 200)) }
    }

    private fun backupJson(tracks: String, playlists: String = "[]", channels: String = "[]") =
        gzip("{\"format\":\"dev.ytlisten.library\",\"version\":1,\"tracks\":$tracks,\"playlists\":$playlists,\"channels\":$channels}")

    @Test fun rejectsInconsistentContent() {
        assertRejected(LibraryBackupException.Reason.INVALID) { read(backupJson("[{\"id\":\"$yt\"},{\"id\":\"$yt\"}]")) }
        assertRejected(LibraryBackupException.Reason.INVALID) {
            read(backupJson("[{\"id\":\"$yt\"}]", playlists = "[{\"name\":\"P\",\"trackIds\":[\"$yt2\"]}]"))
        }
        assertRejected(LibraryBackupException.Reason.INVALID) { read(backupJson("[]", channels = "[{\"id\":\"../../etc\"}]")) }
        assertRejected(LibraryBackupException.Reason.INVALID) {
            read(backupJson("[]", channels = "[{\"id\":\"$channelId\"},{\"id\":\"$channelId\"}]"))
        }
        assertRejected(LibraryBackupException.Reason.INVALID) { read(backupJson("[{\"id\":\"\"}]")) }
    }

    @Test fun skipsTracksOfUnknownSourcesAndTheirPlaylistEntries() {
        val backup = read(backupJson(
            "[{\"id\":\"$yt\"},{\"id\":\"xx.future-source\"}]",
            playlists = "[{\"name\":\"P\",\"trackIds\":[\"xx.future-source\",\"$yt\",\"$yt\"]}]",
        ))
        assertEquals(1, backup.skippedTracks)
        assertEquals(1, empty.import(backup).second.skippedTracks)
        assertEquals(listOf(yt), backup.tracks.map { it.id })
        assertEquals(listOf(yt), backup.playlists.single().trackIds) // duplicates dropped too
    }

    @Test fun normalisesValues() {
        val longTitle = "t".repeat(5_000)
        val t = read(backupJson(
            "[{\"id\":\"$yt\",\"title\":\"$longTitle\",\"durationSec\":-50,\"addedAt\":-1,\"playCount\":-3,\"lastPlayedAt\":0,\"lastPositionMs\":-9,\"unknownField\":true}]",
            playlists = "[{\"name\":\"   \"}]",
        ))
        val track = t.tracks.single()
        assertEquals(1_000, track.title.length)
        assertEquals(-1, track.durationSec)
        assertEquals(0, track.addedAt)
        assertEquals(0, track.playCount)
        assertNull(track.lastPlayedAt)
        assertEquals(0, track.lastPositionMs)
        assertEquals("Playlist", t.playlists.single().name)
    }

    @Test fun validTrackIdsRoundTripWithoutChangingPlaylistEntries() {
        val ids = listOf(
            "Ab_-0123456",
            requireNotNull(SoundCloudId.of("a".repeat(100), "b".repeat(96))),
            requireNotNull(NavidromeId.of("Mc_" + "1".repeat(117))),
            requireNotNull(NavidromeId.of("Mc_" + "1".repeat(117), "a".repeat(32))),
            requireNotNull(NavidromeId.of("Mc_" + "1".repeat(117), "b".repeat(32))),
        )
        val source = empty.copy(
            tracks = ids.map { track(it) },
            playlists = listOf(PlaylistEntity(1, "Sources", 100)),
            refs = ids.mapIndexed { position, id -> PlaylistTrackRef(1, id, position) },
        )

        val (restored, summary) = empty.import(read(export(source)))
        assertEquals(ids.toSet(), restored.tracks.map { it.id }.toSet())
        assertEquals(ids, restored.trackIdsOf(1))
        assertEquals(3, summary.serverTracksAdded)
        assertEquals(0, summary.skippedTracks)
    }

    // ---- merge ----

    @Test fun importIntoEmptyLibraryAddsEverythingWithoutDownloading() {
        val (lib, summary) = empty.import(read(export()))
        assertEquals(LibraryImportResult(tracksAdded = 3, playlistsAdded = 3, channelsAdded = 1, favoritesAdded = 1, serverTracksAdded = 1), summary)
        for (t in lib.tracks) {
            assertEquals(DownloadState.STREAMING.name, t.downloadState)
            assertNull(t.localPath)
            assertNull(t.localThumbPath)
            assertEquals(0, t.fileSizeBytes)
            assertNull(t.sourceUsed)
        }
        val y = lib.tracks.first { it.id == yt }
        assertEquals("Renamed by me", y.title)
        assertEquals("https://i.ytimg.com/vi/$yt/hqdefault.jpg", y.thumbnailUrl)
        assertEquals(7, y.playCount)
        assertEquals(61_000, y.lastPositionMs)
        assertEquals(3_000, y.addedAt)
        assertNull(lib.tracks.first { it.id == nd }.thumbnailUrl)

        val mixes = lib.playlists.filter { it.name == "Mix" }.sortedBy { it.createdAt }
        assertEquals(2, mixes.size)
        assertEquals(listOf(nd, yt), lib.trackIdsOf(mixes[0].id))
        assertEquals(listOf(sc), lib.trackIdsOf(mixes[1].id))
        assertEquals(emptyList<String>(), lib.trackIdsOf(lib.playlists.single { it.name == "Empty" }.id))

        val c = lib.channels.single()
        assertTrue(c.autoDownload)
        assertNull("Auto-download starts from the next refresh, never back-fills", c.lastSeenVideoId)
    }

    @Test fun repeatImportsAddNothing() {
        val backup = read(export())
        val (once, _) = empty.import(backup)
        val (plan, summary) = LibraryImportPlanner.plan(once, backup)
        assertEquals(LibraryImportResult(0, 0, 0, 0), summary)
        assertEquals(ImportPlan(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList()), plan)

        // Importing the library's own backup into itself changes nothing either.
        val (selfPlan, selfSummary) = LibraryImportPlanner.plan(sampleLibrary, backup)
        assertEquals(LibraryImportResult(0, 0, 0, 0), selfSummary)
        assertEquals(ImportPlan(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList()), selfPlan)
    }

    @Test fun sameNamedPlaylistsStayDistinctAcrossImports() {
        val other = LibrarySnapshot(
            tracks = listOf(track(yt)),
            playlists = listOf(PlaylistEntity(1, "Mix", 100), PlaylistEntity(2, "Mix", 200), PlaylistEntity(3, "Mix", 300)),
            refs = listOf(PlaylistTrackRef(1, yt, 0), PlaylistTrackRef(2, yt, 0), PlaylistTrackRef(3, yt, 0)),
            channels = emptyList(),
        )
        val backup = read(export(other))
        val (lib, summary) = sampleLibrary.import(backup)
        // "Mix"@100 and "Mix"@200 already exist; only "Mix"@300 is new.
        assertEquals(1, summary.playlistsAdded)
        assertEquals(1, summary.playlistsUpdated)
        assertEquals(3, lib.playlists.count { it.name == "Mix" })
        assertEquals(listOf(yt), lib.trackIdsOf(lib.playlists.single { it.name == "Mix" && it.createdAt == 300L }.id))
        // Mix@200 had only sc; yt is appended after it, keeping the old position gap.
        assertEquals(listOf(PlaylistTrackRef(2, sc, 5), PlaylistTrackRef(2, yt, 6)), lib.refs.filter { it.playlistId == 2L }.sortedBy { it.position })
        // Mix@100 already had yt: unchanged.
        assertEquals(listOf(nd, yt), lib.trackIdsOf(1))

        val (_, again) = lib.import(backup)
        assertEquals(LibraryImportResult(0, 0, 0, 0), again)
    }

    @Test fun duplicateIdenticalPlaylistsInOneFileAreEachImportedOnce() {
        val backup = read(backupJson("[]", playlists = "[{\"name\":\"Twin\",\"createdAt\":5},{\"name\":\"Twin\",\"createdAt\":5}]"))
        val (lib, summary) = empty.import(backup)
        assertEquals(2, summary.playlistsAdded)
        val (_, again) = lib.import(backup)
        assertEquals(0, again.playlistsAdded)
    }

    @Test fun reimportMatchesUnrenamedTwinWithoutAddingTracksToIt() {
        val source = sampleLibrary.copy(
            playlists = listOf(PlaylistEntity(1, "Twin", 100), PlaylistEntity(2, "Twin", 100)),
            refs = listOf(PlaylistTrackRef(1, nd, 0), PlaylistTrackRef(2, yt, 0), PlaylistTrackRef(2, sc, 1)),
        )
        val backup = read(export(source))
        val (restored, _) = empty.import(backup)
        val edited = restored.copy(
            playlists = listOf(restored.playlists[0].copy(name = "Renamed"), restored.playlists[1]),
            refs = listOf(PlaylistTrackRef(1, nd, 0), PlaylistTrackRef(2, sc, 0), PlaylistTrackRef(2, yt, 1)),
        )

        val (merged, summary) = edited.import(backup)
        assertEquals(1, summary.playlistsAdded)
        assertEquals(0, summary.playlistsUpdated)
        assertEquals("Renamed", merged.playlists.first().name)
        assertEquals(listOf(nd), merged.trackIdsOf(1))
        assertEquals(listOf(sc, yt), merged.trackIdsOf(2))
        assertEquals(listOf(nd), merged.trackIdsOf(3))
        assertEquals(LibraryImportResult(0, 0, 0, 0), merged.import(backup).second)
    }

    @Test fun reversedTwinsUseExactAndContainmentMatchesTogether() {
        val source = sampleLibrary.copy(
            playlists = listOf(PlaylistEntity(1, "Twin", 100), PlaylistEntity(2, "Twin", 100)),
            refs = listOf(PlaylistTrackRef(1, nd, 0), PlaylistTrackRef(2, sc, 0)),
        )
        val local = source.copy(
            refs = listOf(PlaylistTrackRef(1, sc, 0), PlaylistTrackRef(2, nd, 0), PlaylistTrackRef(2, yt, 5)),
        )
        val backup = read(export(source))

        val (merged, summary) = local.import(backup)
        assertEquals(LibraryImportResult(0, 0, 0, 0), summary)
        assertEquals(local, merged)
        assertEquals(LibraryImportResult(0, 0, 0, 0), merged.import(backup).second)
    }

    @Test fun containmentCanMoveAnEarlierPairToCoverAnotherTwin() {
        val source = sampleLibrary.copy(
            playlists = List(3) { PlaylistEntity(it + 1L, "Twin", 100) },
            refs = listOf(PlaylistTrackRef(1, sc, 0), PlaylistTrackRef(2, yt, 0), PlaylistTrackRef(3, nd, 0)),
        )
        val local = source.copy(
            tracks = source.tracks + track(yt2),
            refs = listOf(
                PlaylistTrackRef(1, sc, 0), PlaylistTrackRef(1, nd, 1),
                PlaylistTrackRef(2, nd, 0), PlaylistTrackRef(2, yt2, 1),
                PlaylistTrackRef(3, yt, 0), PlaylistTrackRef(3, yt2, 1),
            ),
        )

        val (merged, summary) = local.import(read(export(source)))
        assertEquals(LibraryImportResult(0, 0, 0, 0), summary)
        assertEquals(local, merged)
    }

    @Test fun reimportMatchesNewExactCopiesAlongsideAnEditedTwin() {
        val source = sampleLibrary.copy(
            playlists = List(3) { PlaylistEntity(it + 1L, "Twin", 100) },
            refs = listOf(
                PlaylistTrackRef(1, yt, 0), PlaylistTrackRef(1, sc, 1),
                PlaylistTrackRef(2, nd, 0),
                PlaylistTrackRef(3, sc, 0), PlaylistTrackRef(3, yt, 1),
            ),
        )
        val local = source.copy(
            tracks = source.tracks + track(yt2),
            playlists = listOf(PlaylistEntity(1, "Twin", 100)),
            refs = listOf(PlaylistTrackRef(1, yt, 0), PlaylistTrackRef(1, sc, 1), PlaylistTrackRef(1, yt2, 5)),
        )
        val backup = read(export(source))

        val (merged, summary) = local.import(backup)
        assertEquals(LibraryImportResult(0, 2, 0, 0), summary)
        assertEquals(listOf(yt, sc, yt2), merged.trackIdsOf(1))
        assertEquals(listOf(yt, sc), merged.trackIdsOf(2))
        assertEquals(listOf(nd), merged.trackIdsOf(3))
        assertEquals(LibraryImportResult(0, 0, 0, 0), merged.import(backup).second)
    }

    @Test fun editedTwinsWithNoExactMatchStillAppendByLocalId() {
        val source = sampleLibrary.copy(
            playlists = listOf(PlaylistEntity(1, "Twin", 100), PlaylistEntity(2, "Twin", 100)),
            refs = listOf(PlaylistTrackRef(1, nd, 0), PlaylistTrackRef(1, yt, 1), PlaylistTrackRef(2, sc, 0)),
        )
        val edited = source.copy(
            playlists = source.playlists.reversed(),
            refs = listOf(PlaylistTrackRef(1, yt, 3), PlaylistTrackRef(2, nd, 7)),
        )

        val (plan, _) = LibraryImportPlanner.plan(edited, read(export(source)))
        assertEquals(listOf(PlaylistAppend(1, 4, listOf(nd)), PlaylistAppend(2, 8, listOf(sc))), plan.appends)
        assertTrue(plan.newPlaylists.isEmpty())
    }

    @Test fun incompleteContainmentKeepsTheExactPair() {
        val source = sampleLibrary.copy(
            playlists = listOf(PlaylistEntity(1, "Twin", 100), PlaylistEntity(2, "Twin", 100)),
            refs = listOf(PlaylistTrackRef(1, nd, 0), PlaylistTrackRef(2, sc, 0)),
        )
        val local = source.copy(
            refs = listOf(PlaylistTrackRef(1, sc, 0), PlaylistTrackRef(2, yt, 0)),
        )
        val backup = read(export(source))

        val (merged, summary) = local.import(backup)
        assertEquals(1, summary.playlistsUpdated)
        assertEquals(listOf(sc), merged.trackIdsOf(1))
        assertEquals(listOf(yt, nd), merged.trackIdsOf(2))
        assertEquals(LibraryImportResult(0, 0, 0, 0), merged.import(backup).second)
    }

    @Test fun exactPairStaysUntouchedWhenFallbackAppendsAndCreatesCopies() {
        val source = sampleLibrary.copy(
            tracks = sampleLibrary.tracks + track(yt2),
            playlists = List(4) { PlaylistEntity(it + 1L, "Twin", 100) },
            refs = listOf(
                PlaylistTrackRef(1, nd, 0), PlaylistTrackRef(2, yt, 0),
                PlaylistTrackRef(3, nd, 0), PlaylistTrackRef(3, sc, 1), PlaylistTrackRef(4, yt2, 0),
            ),
        )
        val local = source.copy(
            playlists = source.playlists.take(3).reversed(),
            refs = listOf(PlaylistTrackRef(1, yt2, 0), PlaylistTrackRef(2, sc, 0), PlaylistTrackRef(3, sc, 0)),
        )
        val backup = read(export(source))

        val (merged, summary) = local.import(backup)
        assertEquals(1, summary.playlistsAdded)
        assertEquals(2, summary.playlistsUpdated)
        assertEquals(listOf(yt2), merged.trackIdsOf(1))
        assertEquals(listOf(sc, nd), merged.trackIdsOf(2))
        assertEquals(listOf(sc, yt), merged.trackIdsOf(3))
        assertEquals(listOf(nd, sc), merged.trackIdsOf(4))
        assertEquals(LibraryImportResult(0, 0, 0, 0), merged.import(backup).second)
    }

    @Test fun reimportIgnoresPartialMembershipMatchesCreatedByAppending() {
        val localOnly = "abcdefghij0"
        val source = sampleLibrary.copy(
            playlists = List(3) { PlaylistEntity(it + 1L, "Twin", 100) },
            refs = listOf(
                PlaylistTrackRef(1, yt, 0), PlaylistTrackRef(2, nd, 0),
                PlaylistTrackRef(3, yt, 0), PlaylistTrackRef(3, sc, 1),
            ),
        )
        val edited = source.copy(
            tracks = source.tracks + track(localOnly),
            refs = listOf(PlaylistTrackRef(1, sc, 0), PlaylistTrackRef(2, localOnly, 0), PlaylistTrackRef(3, localOnly, 0)),
        )
        val backup = read(export(source))
        val (merged, summary) = edited.import(backup)

        assertEquals(3, summary.playlistsUpdated)
        assertEquals(listOf(sc, yt), merged.trackIdsOf(1)) // Now has the third playlist's exact membership.
        assertEquals(LibraryImportResult(0, 0, 0, 0), merged.import(backup).second)
    }

    @Test fun reimportMatchesPlaylistWhoseNameWasTruncatedAtWhitespace() {
        val prefix = "x".repeat(999)
        val source = empty.copy(playlists = listOf(PlaylistEntity(1, "$prefix tail", 100)))
        val backup = read(export(source))
        val (restored, _) = empty.import(backup)

        assertEquals(0, restored.import(backup).second.playlistsAdded)
        assertEquals(prefix, restored.playlists.single().name)

        // Older imports can already have stored the truncated name with its trailing space.
        val older = restored.copy(playlists = listOf(restored.playlists.single().copy(name = "$prefix ")))
        assertEquals(0, older.import(backup).second.playlistsAdded)
    }

    @Test fun largeMergeMatchesPlaylistMembershipAcrossReversedTwins() {
        val count = 1_000
        val tracks = List(count + 99) { track("t" + it.toString().padStart(10, '0')) }
        val local = empty.copy(
            tracks = tracks,
            playlists = List(count) { PlaylistEntity(it + 1L, "Twin", 100) },
            refs = List(count) { i ->
                List(100) { position -> PlaylistTrackRef(i + 1L, tracks[i + position].id, position) }
            }.flatten(),
        )
        val backup = read(export(local))

        val (plan, summary) = LibraryImportPlanner.plan(local, backup.copy(playlists = backup.playlists.reversed()))
        assertTrue(plan.newPlaylists.isEmpty())
        assertTrue(plan.appends.isEmpty())
        assertEquals(LibraryImportResult(0, 0, 0, 0), summary)
    }

    @Test fun largeIncompleteGroupReimportsWithStableIdOrder() {
        val count = 404
        val localOnly = "abcdefghij0"
        val repeated = "abcdefghij1"
        val source = sampleLibrary.copy(
            tracks = sampleLibrary.tracks + listOf(track(yt2), track(repeated)),
            playlists = List(count) { PlaylistEntity(it + 1L, "Twin", 100) },
            refs = listOf(
                PlaylistTrackRef(1, nd, 0), PlaylistTrackRef(2, yt, 0),
                PlaylistTrackRef(3, nd, 0), PlaylistTrackRef(3, sc, 1), PlaylistTrackRef(4, yt2, 0),
            ) + List(count - 4) { PlaylistTrackRef(it + 5L, repeated, 0) },
        )
        val local = source.copy(
            tracks = source.tracks + track(localOnly),
            refs = listOf(PlaylistTrackRef(1, yt2, 0), PlaylistTrackRef(2, sc, 0)) +
                List(count - 2) { PlaylistTrackRef(it + 3L, localOnly, 0) },
        )
        val backup = read(export(source))

        // On reimport the repeated membership alone exhausts the containment budget.
        val (merged, summary) = local.import(backup)
        assertEquals(count, summary.playlistsUpdated)
        assertEquals(listOf(yt2, nd), merged.trackIdsOf(1))
        assertEquals(listOf(localOnly, yt2), merged.trackIdsOf(4))
        assertEquals(LibraryImportResult(0, 0, 0, 0), merged.import(backup).second)
    }

    @Test fun mergesIntoExistingTracksWithoutLosingAnything() {
        val existing = LibrarySnapshot(
            tracks = listOf(
                // Not a favourite here, favourite in the backup; played less, but more recently.
                track(yt, title = "My own title", addedAt = 9_999, favorite = false, playCount = 2, lastPlayedAt = 90_000, lastPositionMs = 5_000),
                // Favourite here but not in the backup: stays a favourite.
                track(sc, favorite = true, playCount = 0),
            ),
            playlists = emptyList(), refs = emptyList(), channels = emptyList(),
        )
        val backup = read(backupJson(
            "[{\"id\":\"$yt\",\"title\":\"Old title\",\"addedAt\":1,\"favorite\":true,\"playCount\":7,\"lastPlayedAt\":50000,\"lastPositionMs\":61000}," +
                "{\"id\":\"$sc\",\"favorite\":false,\"playCount\":3,\"lastPlayedAt\":10,\"lastPositionMs\":400}]",
        ))
        val (lib, summary) = existing.import(backup)
        assertEquals(LibraryImportResult(tracksAdded = 0, playlistsAdded = 0, channelsAdded = 0, favoritesAdded = 1, tracksUpdated = 2), summary)

        val y = lib.tracks.single { it.id == yt }
        assertEquals("My own title", y.title)
        assertEquals(9_999, y.addedAt)
        assertTrue(y.favorite)
        assertEquals(7, y.playCount)
        assertEquals(90_000L, y.lastPlayedAt) // local play is newer: its position stays
        assertEquals(5_000, y.lastPositionMs)
        assertEquals(DownloadState.DONE.name, y.downloadState)
        assertTrue(y.localPath != null)

        val s = lib.tracks.single { it.id == sc }
        assertTrue(s.favorite)
        assertEquals(3, s.playCount)
        assertEquals(10L, s.lastPlayedAt) // only the backup has played it: its position comes along
        assertEquals(400, s.lastPositionMs)
    }

    @Test fun existingChannelsAreLeftAlone() {
        val existing = LibrarySnapshot(emptyList(), emptyList(), emptyList(), listOf(channel(autoDownload = false)))
        val backup = read(backupJson("[]", channels = "[{\"id\":\"$channelId\",\"name\":\"Other\",\"autoDownload\":true}]"))
        val (lib, summary) = existing.import(backup)
        assertEquals(0, summary.channelsAdded)
        assertEquals(channel(autoDownload = false), lib.channels.single())
    }

    @Test fun planOnlyTouchesWhatChanges() {
        val (plan, _) = LibraryImportPlanner.plan(sampleLibrary, read(backupJson("[{\"id\":\"$yt\",\"playCount\":1}]")))
        assertEquals(emptyList<TrackMerge>(), plan.trackMerges)
    }
}
