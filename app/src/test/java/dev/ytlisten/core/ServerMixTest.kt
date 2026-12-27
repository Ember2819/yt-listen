package dev.ytlisten.core

import dev.ytlisten.extract.NavidromeAccount
import dev.ytlisten.extract.Subsonic
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerMixTest {
    private val server = NavidromeAccount("https://music.example.org", "sam", "salt", "test").let {
        it.copy(legacyOwner = it.origin, legacySongs = setOf("nd.first", "nd.second"))
    }
    private fun song(id: Int, artist: String = "Artist $id") =
        VideoItem("nd.$id", "Song $id", artist, null, 120, null)

    @Test fun excludesUnrelatedSourcesAndDuplicatesEvenInSmallLibraries() {
        val single = song(1)
        val mix = sequenceMix(listOf(listOf(single, single, single.copy(id = "abcdefghijk"),
            single.copy(id = "sc.artist.track"), single.copy(id = "nd.")), listOf(single)))
        assertEquals(listOf(single), mix)
        assertTrue(sequenceMix(emptyList()).isEmpty())
    }

    @Test fun picksFromDifferentAlbumsBeforeRepeatingArtists() {
        val albums = List(5) { album -> List(15) { song(album * 100 + it, "Artist $album") } }
        val mix = sequenceMix(albums, Random(1))
        assertEquals(25, mix.size)
        assertEquals(25, mix.distinctBy { it.id }.size)
        assertEquals(5, mix.take(5).map { it.channelName }.distinct().size)
        assertTrue(mix.zipWithNext().all { (a, b) -> a.channelName != b.channelName })
        assertNotEquals(mix, sequenceMix(albums, Random(2)))
    }

    @Test fun allowsAnArtistOnlyLibrary() {
        val songs = List(4) { song(it, "Only artist") }
        assertEquals(songs.toSet(), sequenceMix(listOf(songs)).toSet())
    }

    @Test fun saveCreatesANewPlaylistWithThePreviewOrder() {
        val url = Subsonic.newPlaylistUrl(server, "  Stars & rain  ", listOf("nd.second", "nd.first"))
        assertEquals("/rest/createPlaylist", url.encodedPath)
        assertEquals("Stars & rain", url.queryParameter("name"))
        assertFalse("playlistId" in url.queryParameterNames)
        assertEquals(listOf("second", "first"), url.queryParameterValues("songId"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsUnlinkedSongBeforeMakingAServerRequest() {
        Subsonic.newPlaylistUrl(server, "Mix", listOf("nd.first", "nd.unlinked"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsYoutubeIdsBeforeMakingAServerRequest() {
        Subsonic.newPlaylistUrl(server, "Mix", listOf("nd.first", "abcdefghijk"))
    }

    @Test fun saveUsesRawSongIdsAfterRelogin() {
        val ids = listOf("second", "first").map { requireNotNull(NavidromeId.of(it, server.origin)) }
        val relogin = server.copy(salt = "new-salt", token = "new-token")
        val url = Subsonic.newPlaylistUrl(relogin, "Mix", ids)
        assertEquals(listOf("second", "first"), url.queryParameterValues("songId"))
        assertEquals("new-token", url.queryParameter("t"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsAMixContainingAnotherAccountsSong() {
        val first = requireNotNull(NavidromeId.of("s1", server.origin))
        val other = requireNotNull(NavidromeId.of("s1", server.copy(user = "another").origin))
        Subsonic.newPlaylistUrl(server, "Mix", listOf(first, other))
    }
}
