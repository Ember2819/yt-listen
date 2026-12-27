package dev.ytlisten.data

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.lang.reflect.Proxy

class PlaylistDownloadClaimsTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun claimsOnlyConfirmedMissingMembersInPlaylistOrder() = runTest {
        val audio = files.newFile().apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val rows = listOf(
            PlaylistDownloadCandidate("retry", "FAILED", null, 0),
            PlaylistDownloadCandidate("new", "STREAMING", null, 0),
            PlaylistDownloadCandidate("complete", "DONE", audio.path, 3),
            PlaylistDownloadCandidate("truncated", "DONE", audio.path, 4),
            PlaylistDownloadCandidate("paused", "PAUSED", null, 0),
            PlaylistDownloadCandidate("unconfirmed", "DONE", null, 0),
        )
        val writes = Writes()
        val confirmed = setOf("removed", "paused", "truncated", "complete", "retry")
        val claims = dao(rows, writes).claimPlaylistDownloads(42, confirmed)

        assertEquals(listOf("retry", "truncated", "paused"), claims.map { it.id })
        assertEquals(listOf("FAILED", "DONE", "PAUSED"), claims.map { it.downloadState })
        assertEquals(listOf(Triple("truncated", audio.path, 4L)), writes.invalidated)
        assertEquals(listOf(claims.map { it.id }), writes.queued)
        assertTrue(audio.isFile)
    }

    @Test fun everyClaimIsRecordedInBoundedBatchesBeforeSchedulingCanBegin() = runTest {
        val rows = List(2_005) { PlaylistDownloadCandidate("song-$it", "STREAMING", null, 0) }
        val ids = rows.map { it.id }
        val writes = Writes()
        val claims = dao(rows, writes).claimPlaylistDownloads(42, ids.reversed().toSet())
        assertEquals(ids, claims.map { it.id })
        assertEquals(ids, writes.queued.flatten())
        assertTrue(writes.queued.all { it.size in 1..999 })
    }

    private class Writes {
        val queued = mutableListOf<List<*>>()
        val invalidated = mutableListOf<Triple<String, String?, Long>>()
    }

    private fun dao(rows: List<PlaylistDownloadCandidate>, writes: Writes): TrackDao =
        Proxy.newProxyInstance(TrackDao::class.java.classLoader, arrayOf(TrackDao::class.java)) { _, method, args ->
            when (method.name) {
                "playlistDownloadCandidates" -> {
                    assertEquals(42L, args[0])
                    rows
                }
                "invalidateCompletedDownload" -> {
                    writes.invalidated += Triple(args[0] as String, args[1] as String?, args[2] as Long)
                }
                "queueDownloads" -> {
                    writes.queued.add(args[0] as List<*>)
                    Unit
                }
                else -> error("Unexpected call to ${method.name}")
            }
        } as TrackDao
}
