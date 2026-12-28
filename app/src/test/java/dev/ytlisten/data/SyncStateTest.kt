package dev.ytlisten.data

import dev.ytlisten.data.Field.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.UUID

class SyncStateTest {
    private val song = "abcdefghijk"
    private val other = "nd.song123"
    private val day = 20_000L
    private val writerA = UUID.randomUUID().toString()
    private val writerB = UUID.randomUUID().toString()
    private val writerC = UUID.randomUUID().toString()
    private val playlist = SyncPlaylist(legacyListId(20, 0), "Mix", 20, listOf(Entry(other, 0), Entry(song, 1)))
    private val channel = BackupChannel("UC123")
    private val track = BackupTrack(song, "Song", favorite = true, lastPlayedAt = 80, lastPositionMs = 12_000)
    private val empty = SyncState(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
    private val base = empty.copy(
        tracks = listOf(track, BackupTrack(other)), channels = listOf(channel), playlists = listOf(playlist),
        daily = listOf(Daily(song, day, "Song", "Channel")),
        counters = listOf(Contribution(song, -1, "", 7), Contribution(song, day, "", 3, 3000)),
    )

    private fun mark(field: Field, id: String, time: Int, member: String = "") =
        SyncMark(field, id, member, time.toString().padStart(13, '0') + writerA)

    private fun SyncState.play(writer: String, n: Int) = copy(counters = counters +
        listOf(Contribution(song, -1, writer, n), Contribution(song, day, writer, n, n * 1000L)))

    @Test fun legacyCopyAndThreeIndependentDevicesConverge() {
        val a = base.play(writerA, 2)
        val b = base.play(writerB, 4)
        val c = base.play(writerC, 1)
        val ab = a.merge(b)
        val abc = c.merge(ab)
        for (result in listOf(abc, abc.merge(abc), ab.merge(abc).merge(b), a.merge(c.merge(b)), b.merge(a).merge(abc))) {
            val decoded = SyncFormat.decode(SyncFormat.encode(result))
            val totals = decoded.totals()
            assertEquals(14, totals.getValue(song to -1L).plays)
            assertEquals(10, totals.getValue(song to day).plays)
            assertEquals(10_000L, totals.getValue(song to day).ms)
            assertEquals(playlist, decoded.playlists.single())
        }
        val later = base.play(writerA, 5).merge(abc)
        assertEquals(17, later.merge(a).totals().getValue(song to -1L).plays)
    }

    @Test fun concurrentFavoritePositionAndLastPlayAreIndependent() {
        val a = base.copy(tracks = listOf(track.copy(favorite = false, lastPlayedAt = 500), BackupTrack(other)),
            marks = listOf(mark(FAVORITE, song, 5)))
        val b = base.copy(tracks = listOf(track.copy(lastPositionMs = 0), BackupTrack(other)),
            marks = listOf(mark(POSITION, song, 6), mark(FAVORITE, song, 4)))
        for (s in listOf(a.merge(b), b.merge(a), base.merge(a.merge(b)))) {
            val t = s.tracks.first()
            assertFalse(t.favorite)
            assertEquals(500L, t.lastPlayedAt)
            assertEquals(0L, t.lastPositionMs)
        }
    }

    @Test fun removalsAndRenameSurviveReorderAndRelay() {
        val edited = base.copy(
            playlists = listOf(playlist.copy(name = "Renamed", entries = listOf(Entry(song, 1)))),
            channels = emptyList(),
            marks = listOf(mark(NAME, playlist.id, 7), mark(REMOVE, playlist.id, 6, other), mark(UNSAVE_CHANNEL, channel.id, 5)),
        )
        val reordered = base.copy(playlists = listOf(playlist.copy(entries = listOf(Entry(song, 0), Entry(other, 1)))),
            marks = listOf(mark(ORDER, playlist.id, 9, song), mark(ORDER, playlist.id, 9, other)))
        val joined = base.merge(edited.merge(reordered))
        assertEquals("Renamed", joined.playlists.single().name)
        assertEquals(listOf(Entry(song, 0)), joined.playlists.single().entries)
        assertTrue(joined.channels.isEmpty())
        val restored = joined.merge(base.copy(marks = listOf(mark(ADD, playlist.id, 11, other), mark(CHANNEL, channel.id, 10))))
        assertEquals(2, restored.playlists.single().entries.size)
        assertEquals(channel, restored.channels.single())
        val deleted = empty.copy(marks = listOf(mark(DELETE_LIST, playlist.id, 12)))
        assertTrue(deleted.merge(restored).merge(base).playlists.isEmpty())
    }

    @Test fun trackRemovalKeepsStatsAndReAddDoesNotBringBackOldPlaysOrMembership() {
        val deleted = empty.copy(marks = listOf(mark(DELETE, song, 8))).merge(base)
        assertEquals(listOf(other), deleted.tracks.map { it.id })
        assertEquals(base.daily, deleted.daily)
        val reAdded = empty.copy(tracks = listOf(BackupTrack(song)), marks = listOf(mark(SAVE, song, 9)),
            counters = listOf(Contribution(song, -1, writerA, 1)))
        val fresh = base.merge(reAdded.merge(deleted))
        assertFalse(fresh.tracks.single { it.id == song }.favorite)
        assertEquals(1, fresh.totals().getValue(song to -1L).plays)
        assertEquals(listOf(Entry(other, 0)), fresh.playlists.single().entries)
    }

    @Test fun clearWinsAcrossStaleDevicesWithoutResettingTrackPlays() {
        val cleared = empty.copy(marks = listOf(mark(CLEAR, "", 3)))
        val stale = base.play(writerA, 2)
        assertTrue(cleared.merge(stale).daily.isEmpty())
        val newStats = cleared.copy(daily = base.daily, counters = listOf(Contribution(song, day, writerA, 1, 50)))
        val joined = stale.merge(cleared).merge(newStats).merge(stale)
        assertEquals(50, joined.totals().getValue(song to day).ms)
        assertEquals(9, joined.totals().getValue(song to -1L).plays)
    }

    @Test fun snapshotStripsPrivateFieldsAndReconstructsSharedBaseline() {
        val row = LibraryImportPlanner.importedTrack(BackupTrack(other, playCount = 10)).copy(
            localPath = "/audio", localThumbPath = "/private", thumbnailUrl = "https://music.local/?token=secret")
        val library = LibrarySnapshot(listOf(row), emptyList(), emptyList(),
            listOf(ChannelEntity("UC123", "Artist", "file://local", 20, true, "last", 9)))
        val parts = listOf(Contribution(other, -1, writerA, 3), Contribution(song, day, writerB, 1, 500))
        val snapshot = library.toSyncState(listOf(ListenEntity(day, song, "", "", 3500, 4)), parts, emptyList())
        val json = SyncFormat.encode(snapshot).decodeToString()
        for (privateField in listOf("private", "audio", "secret", "autoDownload", "file://", "downloadState")) {
            assertFalse(json.contains(privateField))
        }
        assertEquals(7, snapshot.counters.single { it.writer.isEmpty() && it.day == -1L }.plays)
        assertEquals(3000, snapshot.counters.single { it.writer.isEmpty() && it.day == day }.ms)
        assertEquals("STREAMING", LibraryImportPlanner.importedTrack(snapshot.tracks.single()).downloadState)
    }

    @Test fun backupsKeepProvenanceAndLegacyIdsButStillImportByNameAndMaximum() {
        val list = PlaylistEntity(123, "Name", 10)
        val row = LibraryImportPlanner.importedTrack(track.copy(playCount = 10))
        val library = LibrarySnapshot(listOf(row), listOf(list), emptyList(), emptyList())
        val backup = LibraryBackup.fromLibrary(library, 0, listOf(Contribution(song, -1, writerA, 3)))
        val bytes = ByteArrayOutputStream().also { LibraryBackup.write(backup, it) }
        val valid = LibraryBackup.read(bytes.toByteArray().inputStream())
        assertEquals(3, valid.tracks.single().playSources[writerA])
        val target = library.copy(tracks = listOf(row.copy(playCount = 8)), playlists = emptyList())
        val plan = LibraryImportPlanner.plan(target, valid).plan
        assertEquals(list.syncId, plan.newPlaylists.single().syncId)
        assertEquals(10, plan.trackMerges.single().playCount)
        val legacy = valid.copy(playlists = listOf(BackupPlaylist("Name", 10)))
        assertEquals(legacyListId(10, 0), LibraryImportPlanner.plan(target, legacy).plan.newPlaylists.single().syncId)
        assertNotEquals(legacyListId(10, 1), legacyListId(10, 0))
    }

    @Test fun projectedRoomTotalsRemainStableOnTheNextRound() {
        val joined = base.play(writerA, 2).merge(base.play(writerB, 4))
        val totals = joined.totals()
        val library = LibrarySnapshot(joined.tracks.map { track ->
            LibraryImportPlanner.importedTrack(track.copy(playCount = totals[track.id to -1L]?.plays ?: 0))
        }, emptyList(), emptyList(), emptyList())
        val listening = totals.getValue(song to day)
        val projected = library.toSyncState(
            listOf(ListenEntity(day, song, "", "", listening.ms, listening.plays)),
            joined.counters.filter { it.writer.isNotEmpty() }, joined.marks,
        )
        assertEquals(totals, projected.merge(joined).merge(base).totals())
        assertEquals("301fb614-a746-3159-936e-e6e46cd20f50", legacyListId(10, 0))
    }

    @Test fun simultaneousAddsKeepBothTracksWithDeterministicOrder() {
        val a = base.copy(playlists = listOf(playlist.copy(entries = listOf(Entry(song, 0)))),
            marks = listOf(mark(ADD, playlist.id, 1, song)))
        val b = base.copy(playlists = listOf(playlist.copy(entries = listOf(Entry(other, 0)))),
            marks = listOf(mark(ADD, playlist.id, 2, other)))
        assertEquals(a.merge(b).playlists, b.merge(a).playlists)
        assertEquals(listOf(song, other), a.merge(b).playlists.single().entries.map { it.id })
    }

    @Test fun oversizeUnionCannotStrandADeviceAboveTheTransferLimit() {
        val title = "x".repeat(1000)
        fun many(start: Int) = empty.copy(tracks = List(4500) { BackupTrack("nd." + (start + it), title) })
        val a = many(0)
        val b = many(4500)
        SyncFormat.checkFits(a)
        SyncFormat.checkFits(b)
        assertThrows(IllegalArgumentException::class.java) { SyncFormat.checkFits(a.merge(b)) }
    }

    @Test fun staleEditClockDoesNotFollowADeletedTrackThroughAThirdDevice() {
        val stale = base.copy(
            tracks = listOf(track.copy(title = "Stale rename"), BackupTrack(other)),
            marks = listOf(mark(TITLE, song, 99)),
        )
        val recreated = empty.copy(
            tracks = listOf(BackupTrack(song, "New generation")),
            marks = listOf(mark(DELETE, song, 10), mark(SAVE, song, 11)),
        )
        val rename = recreated.copy(
            tracks = listOf(BackupTrack(song, "Current rename")),
            marks = recreated.marks + mark(TITLE, song, 12),
        )
        val first = recreated.merge(stale)
        assertFalse(first.marks.any { it.field == TITLE && it.id == song })
        val expected = first.merge(rename)
        assertEquals(expected, stale.merge(rename).merge(recreated))
        assertEquals(expected, expected.merge(stale))
        assertEquals("Current rename", expected.tracks.single { it.id == song }.title)
    }

    @Test fun scopedAliasProjectsRefsCountersAndDailyRowsWithoutLeakingTheLocalKey() {
        val origin = "a".repeat(32)
        val scoped = "nd.${origin}~song123"
        val row = LibraryImportPlanner.importedTrack(BackupTrack(other, "Linked", playCount = 8)).copy(
            legacyServerOrigin = origin, downloadState = "DONE", localPath = "/keep/audio",
        )
        val secondAccount = "nd.${"b".repeat(32)}~song123"
        val library = LibrarySnapshot(
            listOf(row, LibraryImportPlanner.importedTrack(BackupTrack(secondAccount, "Different account"))),
            listOf(PlaylistEntity(1, "Mix", 20, playlist.id)), listOf(PlaylistTrackRef(1, other, 0)), emptyList(),
        )
        val local = library.toSyncState(
            listOf(ListenEntity(day, other, "Legacy", "", 300, 1), ListenEntity(day, scoped, "Scoped", "", 1200, 2)),
            listOf(Contribution(scoped, -1, writerA, 3), Contribution(scoped, day, writerA, 2, 1200)),
            listOf(mark(TITLE, scoped, 25)),
        )
        assertEquals(setOf(scoped, secondAccount), local.tracks.map { it.id }.toSet())
        assertEquals(listOf(Entry(scoped, 0)), local.playlists.single().entries)
        assertEquals(8, local.totals().getValue(scoped to -1L).plays)
        assertEquals(1500L, local.totals().getValue(scoped to day).ms)
        assertFalse(SyncFormat.encode(local).decodeToString().contains("/keep/audio"))

        val unlinked = empty.copy(tracks = listOf(BackupTrack(other, "Unknown account")),
            daily = listOf(Daily(other, day, "Unknown", "")),
            counters = listOf(Contribution(other, day, writerC, 1, 500)),
            marks = listOf(mark(FAVORITE, other, 26)))
        val joined = local.merge(unlinked.withoutUnlinkedConflicts(setOf(other)))
        assertEquals(local.tracks.toSet(), joined.tracks.toSet())
        assertEquals(local.totals(), joined.totals())
        assertTrue(joined.marks.none { it.id == other })

        val explicitDelete = empty.copy(marks = listOf(mark(DELETE, scoped, 27)))
        val afterDeletion = joined.merge(explicitDelete)
        assertEquals(listOf(secondAccount), afterDeletion.tracks.map { it.id })
        assertTrue(afterDeletion.playlists.single().entries.isEmpty())
        assertEquals(1500L, afterDeletion.totals().getValue(scoped to day).ms)
    }

    @Test fun backupRetainsWritersAcrossRepeatedImportAndFollowingSync() {
        val localTrack = LibraryImportPlanner.importedTrack(track.copy(playCount = 9))
        val library = LibrarySnapshot(listOf(localTrack), emptyList(), emptyList(), emptyList())
        val localParts = listOf(Contribution(song, -1, writerA, 2))
        val peerBackup = ValidBackup(
            listOf(track.copy(playCount = 11, playSources = mapOf(writerB to 4))),
            emptyList(), emptyList(),
        )
        val first = LibraryImportPlanner.plan(library, peerBackup, existingPlays = localParts).plan
        assertEquals(13, first.trackMerges.single().playCount)
        assertEquals(listOf(Contribution(song, -1, writerB, 4)), first.playSources)
        val updated = library.copy(tracks = listOf(localTrack.copy(playCount = 13)))
        val parts = localParts + first.playSources
        val next = LibraryImportPlanner.plan(updated, peerBackup, existingPlays = parts).plan
        assertTrue(next.trackMerges.isEmpty())
        assertTrue(next.playSources.isEmpty())
        val later = updated.toSyncState(emptyList(), parts, emptyList()).merge(
            empty.copy(tracks = listOf(track), counters = listOf(
                Contribution(song, -1, "", 7), Contribution(song, -1, writerB, 5),
            )),
        )
        assertEquals(14, later.totals().getValue(song to -1L).plays)
    }

    @Test fun malformedOrUnsafeStateRejected() {
        val invalid = listOf(
            base.copy(tracks = listOf(track, track)),
            base.copy(tracks = listOf(track.copy(thumbnailUrl = "file://secret"), BackupTrack(other))),
            base.copy(channels = listOf(channel.copy(autoDownload = true))),
            base.copy(playlists = listOf(playlist.copy(entries = listOf(Entry("missing", 0))))),
            base.copy(marks = listOf(mark(DELETE, "../../bad", 1))),
            base.copy(marks = listOf(mark(SAVE, song, 1).copy(stamp = "9".repeat(49)))),
            base.copy(counters = base.counters + base.counters),
            base.copy(counters = listOf(Contribution(song, day, writerB, -1))),
            base.copy(counters = listOf(Contribution(song, day, writerA, Int.MAX_VALUE, Long.MAX_VALUE))),
            base.copy(daily = emptyList()),
        )
        for (state in invalid) assertThrows(Exception::class.java) { SyncFormat.validate(state) }
        assertThrows(Exception::class.java) { SyncFormat.decode("{}".toByteArray()) }
        assertThrows(Exception::class.java) { SyncFormat.decode(ByteArray(SyncFormat.LIMIT + 1)) }
    }
}
