package dev.ytlisten.extract

import dev.ytlisten.core.AudioQuality
import dev.ytlisten.core.NavidromeId
import dev.ytlisten.core.isShareable
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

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
        assertNull(NavidromeId.origin(id))
        assertTrue(NavidromeId.matchesOrigin(id, "a".repeat(32)))
        assertFalse(isShareable(id))
        assertTrue(isShareable("dQw4w9WgXcQ"))
    }

    @Test
    fun scopedIdsValidateTheOriginAndRawId() {
        val origin = "ab".repeat(16)
        val raw = "Mc_" + "1".repeat(117)
        val id = requireNotNull(NavidromeId.of(raw, origin))
        assertEquals("nd.$origin~$raw", id)
        assertEquals(raw, NavidromeId.songId(id))
        assertEquals(origin, NavidromeId.origin(id))
        assertTrue(NavidromeId.isSong(id))
        assertTrue(NavidromeId.matchesOrigin(id, origin))
        assertFalse(NavidromeId.matchesOrigin(id, "c".repeat(32)))
        assertFalse(isShareable(id))
        assertNull(NavidromeId.of("$origin~$raw"))
        assertNull(NavidromeId.of(raw, origin.uppercase()))
        assertNull(NavidromeId.of(raw, origin.dropLast(1)))
        for (unsafe in listOf("", "../s1", "a/b", "a~b", "a%2fb", "s1\n", raw + "x")) {
            assertNull(NavidromeId.of(unsafe, origin))
        }
        val malformed = "nd.$origin~../s1"
        assertNull(NavidromeId.songId(malformed))
        assertNull(NavidromeId.origin(malformed))
        assertFalse(NavidromeId.matchesOrigin(malformed, origin))
    }

    @Test
    fun accountOriginUsesTheFullNormalizedAddressAndExactUsername() {
        val account = NavidromeAccount("https://music.example.com/navidrome", "Ann", "saltA", "tokenA")
        val relogin = account.copy(url = "https://MUSIC.example.com:443/navidrome/app/#/album/1", salt = "saltB", token = "tokenB")
        assertEquals("fc0615315492fba932f8d30d9f607fcf", account.origin)
        assertEquals(account.origin, relogin.origin)
        assertEquals(account.origin, NavidromeAccount.withPassword(account.url, account.user, "new-password").origin)
        assertNotEquals(account.origin, account.copy(user = "ann").origin)
        assertNotEquals(account.origin, account.copy(user = "Ann ").origin)
        assertNotEquals(account.origin, account.copy(url = "https://music.example.com/other").origin)
        assertNotEquals(account.origin, account.copy(url = "https://other.example.com/navidrome").origin)
        assertNotEquals(account.origin, account.copy(url = "https://music.example.com:8443/navidrome").origin)
        assertNotEquals(account.origin, account.copy(url = "http://music.example.com/navidrome").origin)
        val encodedPath = account.copy(url = "https://music.example.com/music%2Flibrary")
        val literalPath = account.copy(url = "https://music.example.com/music/library")
        assertNotEquals(encodedPath.origin, literalPath.origin)
        assertNotEquals(literalPath.origin, account.copy(url = "https://music.example.com/music//library").origin)
    }

    @Test
    fun recoverOnlyTheServerAndUsernameFromOlderCovers() {
        for (base in listOf("https://music.example.com", "http://[::1]:4533/room%2Fone//shared", "https://music.example.com:9090/sub")) {
            for (user in listOf("A", "a", "Zoë + 一 & ?", "a@example.org")) {
                val account = NavidromeAccount(base, user, "test", "token")
                val old = requireNotNull(account.coverUrl("album?a=1&b=2"))
                assertEquals(account.origin, NavidromeAccount.originFromCover(old))
                val otherSignIn = account.copy(salt = "", token = "enc:0000")
                assertEquals(account.origin, NavidromeAccount.originFromCover(requireNotNull(otherSignIn.coverUrl("other"))))
            }
        }
        val root = "https://music.example.com/rest/getCoverArt"
        for (bad in listOf("", "file:///sdcard/cover.jpg", root, "$root?u=", "$root?u=%20", "$root?u=a&u=b",
            "$root/extra?u=one", "https://music.example.com/cover.jpg?u=one")) {
            assertNull(NavidromeAccount.originFromCover(bad))
        }
    }

    @Test
    fun onlyTheOriginalAccountMayUseAnUnscopedSavedSong() {
        val first = NavidromeAccount("https://music.example.com", "ann", "a", "one")
        val owner = first.copy(legacyOwner = first.origin, legacySongs = setOf("nd.s1"))
        val other = owner.copy(user = "bob")
        assertFalse(first.acceptsSong("nd.s1"))
        assertFalse(owner.acceptsSong("nd.s2"))
        assertFalse(owner.copy(legacyOwner = null).acceptsSong("nd.s1"))
        assertEquals("nd.s1", owner.localSongId("s1"))
        assertTrue(owner.acceptsSong("nd.s1"))
        assertFalse(other.acceptsSong("nd.s1"))
        assertEquals(NavidromeId.of("s1", other.origin), other.localSongId("s1"))
        assertEquals(NavidromeId.of("s2", owner.origin), owner.localSongId("s2"))
        assertTrue(owner.copy(token = "refreshed").acceptsSong("nd.s1"))
        assertNull(other.localSongId("../file"))
    }

    @Test
    fun addressesAreCleanedUp() {
        assertEquals("https://music.example.com", Subsonic.normalizeUrl("music.example.com"))
        assertEquals("https://music.example.com", Subsonic.normalizeUrl(" https://music.example.com/ "))
        assertEquals("https://music.example.com", Subsonic.normalizeUrl("https://music.example.com/app/#/album/123"))
        assertEquals("https://example.com/navidrome", Subsonic.normalizeUrl("https://example.com/navidrome/rest"))
        assertEquals("https://example.com/music%2Flibrary", Subsonic.normalizeUrl("https://example.com/music%2Flibrary/rest"))
        assertEquals("http://192.168.1.20:4533", Subsonic.normalizeUrl("192.168.1.20:4533"))
        assertEquals("http://nas.local:4533", Subsonic.normalizeUrl("nas.local:4533/app/"))
        assertEquals("http://nas:4533", Subsonic.normalizeUrl("nas:4533"))
        assertEquals("https://music.example.com:8443", Subsonic.normalizeUrl("music.example.com:8443"))
        assertEquals("https://music.example.com/My%20Music", Subsonic.normalizeUrl("https://music.example.com/My Music"))
        assertNull(Subsonic.normalizeUrl("https://not a host/with spaces"))
        assertEquals("https://music.example.com/My%20Music%20", Subsonic.savedUrl("https://music.example.com/My Music "))
        assertEquals("https://music.example.com/proxy%20", Subsonic.savedUrl("https://music.example.com/proxy%20"))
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
        assertEquals(listOf("nd.${account.origin}~s1", "nd.${account.origin}~s2"), songs.map { it.id })
        val other = account.copy(user = "bob")
        val otherSongs = Subsonic.songs(response.objAt("album"), "song", other)
        assertNotEquals(songs[0].id, otherSongs[0].id)
        assertEquals("s1", NavidromeId.songId(otherSongs[0].id))
        val relogin = account.copy(salt = "new-salt", token = "new-token")
        assertEquals(songs[0].id, Subsonic.songs(response.objAt("album"), "song", relogin)[0].id)
        assertEquals("Joni", songs[0].channelName)
        assertTrue(songs[0].thumbnailUrl!!.contains("getCoverArt"))
        // A song with no cover art (and no album to borrow one from) has none.
        assertNull(songs[1].thumbnailUrl)
    }

    @Test
    fun playbackAndScrobblingRequireTheSongsAccount() = runBlocking {
        val first = NavidromeAccount("https://music.example.com", "ann", "salt-a", "token-a")
        val second = first.copy(user = "bob", salt = "salt-b", token = "token-b")
        val firstId = requireNotNull(NavidromeId.of("s1", first.origin))
        val secondId = requireNotNull(NavidromeId.of("s1", second.origin))
        val calls = mutableListOf<Triple<NavidromeAccount, String, Map<String, String>>>()
        var current = second
        val backend = NavidromeBackend({ current }, { 0L }) { account, method, params ->
            calls += Triple(account, method, params)
            Http.json.parseToJsonElement("""{"song":{"id":"s1","title":"Home Song","suffix":"flac"}}""").jsonObject
        }

        val failure = runCatching { backend.resolve(firstId, AudioQuality.BEST) }.exceptionOrNull()
        assertTrue(failure is IOException)
        backend.scrobble(firstId)
        val unknown = runCatching { backend.resolve("nd.s1", AudioQuality.BEST) }.exceptionOrNull()
        assertTrue(unknown is IOException && "Link server account" in unknown.message.orEmpty())
        backend.scrobble("nd.s1")
        assertTrue(calls.isEmpty())

        assertEquals("Home Song", backend.resolve(secondId, AudioQuality.BEST).title)
        backend.scrobble(secondId)
        val relogin = first.copy(salt = "new-salt", token = "new-token")
        current = relogin
        assertEquals("Home Song", backend.resolve(firstId, AudioQuality.BEST).title)
        backend.scrobble(firstId)
        assertEquals(listOf(
            Triple(second, "getSong", mapOf("id" to "s1")),
            Triple(second, "scrobble", mapOf("id" to "s1", "submission" to "true")),
            Triple(relogin, "getSong", mapOf("id" to "s1")),
            Triple(relogin, "scrobble", mapOf("id" to "s1", "submission" to "true")),
        ), calls)
    }
}
