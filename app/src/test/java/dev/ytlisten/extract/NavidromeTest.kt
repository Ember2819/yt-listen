package dev.ytlisten.extract

import dev.ytlisten.core.NavidromeId
import dev.ytlisten.core.isShareable
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NavidromeTest {
    @Test
    fun songIdsStayApartFromYouTubeAndSoundCloud() {
        val id = NavidromeId.of("4nmqWTyZ9dQ9y5BtF7u2xV")!!
        assertEquals("nd.4nmqWTyZ9dQ9y5BtF7u2xV", id)
        assertTrue(NavidromeId.isSong(id))
        assertEquals("4nmqWTyZ9dQ9y5BtF7u2xV", NavidromeId.songId(id))
        assertFalse(YouTubeLinks.isVideoId(id))
        assertFalse(NavidromeId.isSong("dQw4w9WgXcQ"))
        assertFalse(NavidromeId.isSong("sc.artist.track"))
        assertNull(NavidromeId.of("../etc"))
        assertFalse(isShareable(id))
        assertTrue(isShareable("dQw4w9WgXcQ"))
    }

    @Test
    fun addressesAreCleanedUp() {
        assertEquals("https://music.example.com", Subsonic.normalizeUrl("music.example.com"))
        assertEquals("https://music.example.com", Subsonic.normalizeUrl(" https://music.example.com/ "))
        assertEquals("https://music.example.com", Subsonic.normalizeUrl("https://music.example.com/app/#/album/123"))
        assertEquals("https://example.com/navidrome", Subsonic.normalizeUrl("https://example.com/navidrome/rest"))
        assertEquals("http://192.168.1.20:4533", Subsonic.normalizeUrl("192.168.1.20:4533"))
        assertEquals("http://nas.local:4533", Subsonic.normalizeUrl("nas.local:4533/app/"))
        assertEquals("http://nas:4533", Subsonic.normalizeUrl("nas:4533"))
        assertEquals("https://music.example.com:8443", Subsonic.normalizeUrl("music.example.com:8443"))
        assertNull(Subsonic.normalizeUrl(""))
        assertNull(Subsonic.normalizeUrl("not an address"))
    }

    @Test
    fun requestsAreSignedWithATokenNotThePassword() {
        val account = NavidromeAccount.withToken("https://music.example.com", "ann", "sesame")
        val url = account.endpoint("ping")
        assertEquals("/rest/ping", url.encodedPath)
        assertEquals("ann", url.queryParameter("u"))
        assertNull(url.queryParameter("p"))
        assertEquals(account.salt, url.queryParameter("s"))
        assertEquals("json", url.queryParameter("f"))
        assertFalse(url.toString().contains("sesame"))
        // The example from the Subsonic API docs.
        assertEquals("26719a1196d2a940705a59634eb18eab", NavidromeAccount.withToken("x", "u", "sesame", salt = "c19b2d").token)
        val fallback = NavidromeAccount.withPassword("https://music.example.com", "ann", "sesame")
        assertEquals("enc:736573616d65", fallback.endpoint("ping").queryParameter("p"))
    }

    @Test
    fun songsAndAlbumsAreRead() {
        val account = NavidromeAccount("https://music.example.com", "ann", "s", "t")
        val response = Http.json.parseToJsonElement(
            """
            {"album":{"id":"al1","name":"Blue","artist":"Joni","year":1971,"songCount":2,"duration":400,"coverArt":"al-al1",
              "song":[
                {"id":"s1","title":"All I Want","artist":"Joni","duration":200,"coverArt":"al-al1","suffix":"flac"},
                {"id":"s2","title":"My Old Man","artist":"Joni","duration":200}
              ]}}
            """,
        ).jsonObject
        val album = Subsonic.album(response.objAt("album")!!, account)!!
        assertEquals("Blue", album.name)
        assertEquals(1971, album.year)
        val songs = Subsonic.songs(response.objAt("album"), "song", account)
        assertEquals(listOf("nd.s1", "nd.s2"), songs.map { it.id })
        assertEquals("Joni", songs[0].channelName)
        assertTrue(songs[0].thumbnailUrl!!.contains("getCoverArt"))
        // A song with no cover art (and no album to borrow one from) has none.
        assertNull(songs[1].thumbnailUrl)
    }
}
