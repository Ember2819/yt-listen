package dev.ytlisten.extract

import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.LyricLine
import dev.ytlisten.core.NavidromeId
import dev.ytlisten.core.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicBoolean

class LyricsTest {
    private fun fixture(name: String): String =
        requireNotNull(javaClass.classLoader?.getResource("lyrics/$name")) { "Missing fixture $name" }.readText()

    private fun json(name: String): JsonElement = Http.json.parseToJsonElement(fixture(name))
    private fun subsonic(name: String): JsonObject = json(name).jsonObject.getValue("subsonic-response").jsonObject
    private fun records(name: String) = Lrclib.records(json(name))

    private fun track(id: String, title: String, channel: String, durationSec: Long) = Track(
        id = id, title = title, channelName = channel, channelId = null, durationSec = durationSec, thumbnailUrl = null,
        addedAt = 0, downloadState = DownloadState.DONE, progress = 1f, localPath = null, fileSizeBytes = 0,
        errorMessage = null, lastPlayedAt = null, playCount = 0, lastPositionMs = 0, favorite = false, sourceUsed = null,
    )

    private fun query(title: String, channel: String, durationSec: Long = 213) =
        requireNotNull(LyricsMatcher.query(title, channel, durationSec)) { "No query for $title" }

    // ---- Reading uploads as songs -----------------------------------------------------------------------

    @Test
    fun noisyYouTubeTitlesBecomeSongAndArtist() {
        query("Rick Astley - Never Gonna Give You Up (Official Music Video)", "Rick Astley").let {
            assertEquals("Never Gonna Give You Up", it.title)
            assertEquals("Rick Astley", it.artist)
            assertFalse(it.artistFromChannel)
        }
        query("Daft Punk ft. Pharrell Williams - Get Lucky [Official Audio] | HD", "DaftPunkVEVO").let {
            assertEquals("Get Lucky", it.title)
            assertEquals("Daft Punk", it.artist)
            assertTrue("Pharrell Williams" in it.artists)
        }
        query("Adele — Hello (Lyrics)", "7clouds").let {
            assertEquals("Hello", it.title)
            assertEquals("Adele", it.artist)
        }
        query("Rick Astley \"Never Gonna Give You Up\" (Lyrics)", "Lyrics Channel").let {
            assertEquals("Never Gonna Give You Up", it.title)
            assertEquals("Rick Astley", it.artist)
        }
        query("Get Lucky (feat. Pharrell Williams & Nile Rodgers) [Radio Edit] Official Video", "Daft Punk").let {
            assertEquals("Get Lucky", it.title)
            assertTrue(it.artists.containsAll(listOf("Daft Punk", "Pharrell Williams", "Nile Rodgers")))
        }
        query("Simon & Garfunkel - The Sound of Silence (Audio)", "SimonGarfunkelVEVO").let {
            assertEquals("The Sound of Silence", it.title)
            assertEquals("Simon & Garfunkel", it.artist)
            assertEquals(listOf("Simon", "Garfunkel"), it.artists)
        }
        query("【MV】YOASOBI「夜に駆ける」Official Music Video", "Ayase / YOASOBI").let {
            assertEquals("夜に駆ける", it.title)
            assertEquals("YOASOBI", it.artist)
        }
        query("Official Video | Coldplay - Yellow", "Coldplay").let {
            assertEquals("Yellow", it.title)
            assertEquals("Coldplay", it.artist)
        }
        // "Title - Artist" when the channel says which half is the artist.
        query("Never Gonna Give You Up - Rick Astley", "Rick Astley").let {
            assertEquals("Never Gonna Give You Up", it.title)
            assertEquals("Rick Astley", it.artist)
        }
        query("Rick Astley - Never Gonna Give You Up - Live at Brixton", "Rick Astley").let {
            assertEquals("Never Gonna Give You Up", it.title)
            assertTrue("live" in it.titleWords)
        }
        assertNull(LyricsMatcher.query("🔥🔥🔥", "Somebody", 100))
    }

    @Test
    fun channelNamesBecomeArtists() {
        assertEquals("Rick Astley", LyricsMatcher.channelArtist("Rick Astley - Topic"))
        assertEquals("Rick Astley", LyricsMatcher.channelArtist("RickAstleyVEVO"))
        assertEquals("Coldplay", LyricsMatcher.channelArtist("Coldplay Official"))
        assertEquals("Lyrical Lemonade", LyricsMatcher.channelArtist("Lyrical Lemonade"))
        query("Never Gonna Give You Up", "RickAstleyVEVO").let {
            assertEquals("Rick Astley", it.artist)
            assertTrue(it.artistFromChannel)
        }
    }

    @Test
    fun searchesStayFewAndPrivate() {
        val fromTitle = Lrclib.searches(query("Rick Astley - Never Gonna Give You Up", "Lyrics Channel"))
        assertEquals(2, fromTitle.size)
        assertEquals("lrclib.net", fromTitle[0].host)
        assertEquals("/api/search", fromTitle[0].encodedPath)
        assertEquals("Never Gonna Give You Up", fromTitle[0].queryParameter("track_name"))
        assertEquals("Rick Astley", fromTitle[0].queryParameter("artist_name"))
        assertNull(fromTitle[1].queryParameter("artist_name"))
        assertEquals("Never Gonna Give You Up", fromTitle[1].queryParameter("track_name"))

        val fromChannel = Lrclib.searches(query("Never Gonna Give You Up", "Rick Astley - Topic"))
        assertEquals("Rick Astley", fromChannel[0].queryParameter("artist_name"))
        assertEquals("Never Gonna Give You Up", fromChannel[1].queryParameter("q"))

        val noArtist = Lrclib.searches(query("Never Gonna Give You Up", ""))
        assertEquals(1, noArtist.size)
        assertEquals("Never Gonna Give You Up", noArtist[0].queryParameter("q"))
    }

    // ---- Picking the recording ---------------------------------------------------------------------------

    @Test
    fun recordsAreReadAndEmptyOnesSkipped() {
        val all = records("lrclib-search-never-gonna.json")
        assertEquals(listOf(101L, 102L, 103L, 104L, 105L), all.map { it.id }) // 106 has no title
        assertEquals(213.0, all[0].durationSec, 0.0)
        assertFalse(all[4].hasLyrics)
    }

    @Test
    fun theStudioRecordingWinsOverLiveKaraokeAndExtendedVersions() {
        val all = records("lrclib-search-never-gonna.json")
        val ranked = LyricsMatcher.ranked(query("Rick Astley - Never Gonna Give You Up (Official Music Video)", "Rick Astley", 212), all)
        assertEquals(101L, ranked.first().id)
        assertFalse(103L in ranked.map { it.id }) // another artist's karaoke take
        assertFalse(105L in ranked.map { it.id }) // no lyrics at all
        assertEquals(101L, LyricsMatcher.best(query("Never Gonna Give You Up", "Rick Astley - Topic", 213), all)?.id)
    }

    @Test
    fun aLiveUploadTakesTheLiveRecording() {
        val all = records("lrclib-search-never-gonna.json")
        assertEquals(102L, LyricsMatcher.best(query("Rick Astley - Never Gonna Give You Up (Live at Brixton)", "Rick Astley", 237), all)?.id)
    }

    @Test
    fun aDifferentSongWithTheSameFirstWordIsNotTaken() {
        val all = records("lrclib-search-hello.json")
        val ranked = LyricsMatcher.ranked(query("Adele - Hello (Official Music Video)", "AdeleVEVO", 367), all)
        assertEquals(listOf(202L), ranked.map { it.id }) // not "Hello, Goodbye", not Lionel Richie's
    }

    @Test
    fun withoutTheArtistOnlyAnUnambiguousExactLengthWillDo() {
        val all = records("lrclib-search-hello.json")
        // Adele's at 295 s and an instrumental at 296 s: there's no telling which this is.
        assertTrue(LyricsMatcher.ranked(query("Hello", "Lofi Uploads", 295), all).isEmpty())
        // Lionel Richie's is the only one that long.
        assertEquals(listOf(203L), LyricsMatcher.ranked(query("Hello", "Lofi Uploads", 252), all).map { it.id })
        // Too far from every length, and no artist to go by.
        assertTrue(LyricsMatcher.ranked(query("Hello", "Lofi Uploads", 270), all).isEmpty())
        // Unknown length: the artist must be named.
        assertTrue(LyricsMatcher.ranked(query("Hello", "Lofi Uploads", -1), all).isEmpty())
        assertEquals(202L, LyricsMatcher.best(query("Hello", "Adele - Topic", -1), all)?.id)
    }

    @Test
    fun artistNamesInsideTheTitleStillMatch() {
        val all = records("lrclib-search-never-gonna.json")
        assertEquals(101L, LyricsMatcher.best(query("Rick Astley Never Gonna Give You Up", "80s Forever", 213), all)?.id)
    }

    // ---- Turning a match into lyrics ---------------------------------------------------------------------

    @Test
    fun syncedLinesAreKeptOnlyWhenTheLengthsAgree() {
        val adele = records("lrclib-search-hello.json").first { it.id == 202L }
        val close = requireNotNull(Lrclib.lyrics(adele, 297))
        assertEquals(2, close.synced.size)
        assertEquals(12_500L, close.synced[0].timeMs)
        assertEquals("Hello, it's me", close.synced[0].text.trim())
        assertEquals("Hello, it's me", close.plain)
        assertEquals("LRCLIB", close.source)

        // A music video with a long intro: every synced line would be early, so only the text is kept.
        val far = requireNotNull(Lrclib.lyrics(adele, 367))
        assertTrue(far.synced.isEmpty())
        assertEquals("Hello, it's me", far.plain)

        // Unknown length: the synced lines are the best there is.
        assertEquals(2, Lrclib.lyrics(adele, -1)?.synced?.size)
    }

    @Test
    fun instrumentalsAndEmptyEntries() {
        val all = records("lrclib-search-hello.json") + records("lrclib-search-never-gonna.json")
        val instrumental = requireNotNull(Lrclib.lyrics(all.first { it.id == 204L }, 296))
        assertTrue(instrumental.instrumental)
        assertTrue(instrumental.synced.isEmpty())
        assertNull(instrumental.plain)
        assertNull(Lrclib.lyrics(all.first { it.id == 105L }, 213))
        // Text from the synced lines when there's no plain copy.
        val syncedOnly = all.first { it.id == 101L }.copy(plainLyrics = null)
        assertEquals("We're no strangers to love\nYou know the rules and so do I", Lrclib.lyrics(syncedOnly, 400)?.plain)
    }

    @Test
    fun navidromeLyricsAreShiftedSortedAndTextKept() {
        val lyrics = requireNotNull(ServerLyrics.structured(subsonic("navidrome-lyrics-by-song-id.json")))
        // Shifted by the 500 ms offset; the blank line and the one with no time are left out.
        assertEquals(listOf(LyricLine(1_500, "First line"), LyricLine(10_000, "Second line")), lyrics.synced)
        assertEquals("First line\n\nSecond line", lyrics.plain)
        assertEquals("Navidrome", lyrics.source)
        assertNull(ServerLyrics.structured(subsonic("navidrome-lyrics-empty.json")))

        val legacy = requireNotNull(ServerLyrics.legacy(subsonic("subsonic-get-lyrics.json")))
        assertTrue(legacy.synced.isEmpty())
        assertEquals("First line\nSecond line", legacy.plain)
    }

    // ---- The repository ----------------------------------------------------------------------------------

    private val account = NavidromeAccount("https://music.example.com", "ann", "s", "t").let {
        it.copy(legacyOwner = it.origin, legacySongs = setOf("nd.abc123"))
    }

    private class Fakes {
        val lrclibUrls = mutableListOf<HttpUrl>()
        val serverCalls = mutableListOf<String>()
        var lrclib: suspend (HttpUrl) -> JsonElement = { error("LRCLIB must not be asked") }
        var server: suspend (String) -> JsonObject = { error("The server must not be asked") }
        var clock = 0L
    }

    private fun repository(f: Fakes, signedIn: Boolean = true) = FreeLyricsRepository(
        account = { if (signedIn) account else null },
        subsonic = { _, method, _ -> f.serverCalls += method; f.server(method) },
        lrclib = { url -> f.lrclibUrls += url; f.lrclib(url) },
        now = { f.clock },
    )

    private val youtube = track("dQw4w9WgXcQ", "Rick Astley - Never Gonna Give You Up (Official Music Video)", "Rick Astley", 213)
    private val serverSong = track("nd.abc123", "Home Song", "Home Artist", 200)

    @Test
    fun youTubeTracksAreFoundOnLrclibAndRemembered() = runBlocking {
        val f = Fakes().apply { lrclib = { json("lrclib-search-never-gonna.json") } }
        val repo = repository(f)
        assertNotNull(repo.lookup(youtube))
        val lyrics = requireNotNull(repo.lookup(youtube))
        assertEquals("LRCLIB", lyrics.source)
        assertEquals(2, lyrics.synced.size)
        assertEquals(1, f.lrclibUrls.size) // the second lookup came from memory
    }

    @Test
    fun noMatchIsNullAndIsRetriedLater() = runBlocking {
        val f = Fakes().apply { lrclib = { json("lrclib-search-hello.json") } }
        val repo = repository(f)
        assertNull(repo.lookup(youtube))
        assertEquals(2, f.lrclibUrls.size) // both searches, no more
        assertNull(repo.lookup(youtube))
        assertEquals(2, f.lrclibUrls.size)
        f.clock += 16 * 60_000L
        assertNull(repo.lookup(youtube))
        assertEquals(4, f.lrclibUrls.size)
    }

    @Test
    fun beingOfflineIsAnErrorAndIsNotRemembered() = runBlocking {
        val f = Fakes().apply { lrclib = { throw UnknownHostException("lrclib.net") } }
        val repo = repository(f)
        try {
            repo.lookup(youtube)
            fail("Expected an error")
        } catch (e: IOException) {
            assertTrue(e is UnknownHostException)
        }
        f.lrclib = { json("lrclib-search-never-gonna.json") }
        assertNotNull(repo.lookup(youtube))
    }

    @Test
    fun serverSongsAskOnlyTheServer() = runBlocking {
        val f = Fakes().apply { server = { subsonic("navidrome-lyrics-by-song-id.json") } }
        val lyrics = repository(f).lookup(serverSong)
        assertEquals("Navidrome", lyrics?.source)
        assertEquals(listOf("getLyricsBySongId"), f.serverCalls)
        assertTrue(f.lrclibUrls.isEmpty())

        // No lyrics on the server: none at all, rather than sending the song to LRCLIB.
        val empty = Fakes().apply { server = { subsonic("navidrome-lyrics-empty.json") } }
        assertNull(repository(empty).lookup(serverSong))
        assertTrue(empty.lrclibUrls.isEmpty())

        val gone = Fakes().apply { server = { throw SubsonicException(70, "Not found") } }
        assertNull(repository(gone).lookup(serverSong))
    }

    @Test
    fun scopedLyricsCheckTheCurrentAccountBeforeTheCacheOrNetwork() = runBlocking {
        val other = account.copy(user = "bob")
        val firstSong = serverSong.copy(id = requireNotNull(NavidromeId.of("abc123", account.origin)))
        val otherSong = serverSong.copy(id = requireNotNull(NavidromeId.of("abc123", other.origin)))
        var current = account
        val calls = mutableListOf<Triple<NavidromeAccount, String, Map<String, String>>>()
        val repo = FreeLyricsRepository(
            account = { current },
            subsonic = { server, method, params ->
                calls += Triple(server, method, params)
                subsonic("navidrome-lyrics-by-song-id.json")
            },
            lrclib = { error("Server song lyrics must not be sent to LRCLIB") },
        )

        assertNotNull(repo.lookup(firstSong))
        current = other
        assertTrue(runCatching { repo.lookup(firstSong) }.exceptionOrNull() is IOException)
        assertNotNull(repo.lookup(otherSong))
        current = account.copy(salt = "new-salt", token = "new-token")
        assertNotNull(repo.lookup(firstSong))
        assertEquals(listOf(
            Triple(account, "getLyricsBySongId", mapOf("id" to "abc123")),
            Triple(other, "getLyricsBySongId", mapOf("id" to "abc123")),
        ), calls)
    }

    @Test
    fun olderServersFallBackToGetLyrics() = runBlocking {
        val f = Fakes().apply {
            server = { method ->
                if (method == "getLyricsBySongId") throw SubsonicException(0, "No such method") else subsonic("subsonic-get-lyrics.json")
            }
        }
        assertEquals("First line\nSecond line", repository(f).lookup(serverSong)?.plain)
        assertEquals(listOf("getLyricsBySongId", "getLyrics"), f.serverCalls)
        assertTrue(f.lrclibUrls.isEmpty())
    }

    @Test
    fun serverFailuresAreErrors() = runBlocking {
        val refused = Fakes().apply { server = { throw SubsonicException(40, "Wrong username or password") } }
        try {
            repository(refused).lookup(serverSong)
            fail("Expected an error")
        } catch (e: SubsonicException) {
            assertEquals(40, e.code)
        }
        try {
            repository(Fakes(), signedIn = false).lookup(serverSong)
            fail("Expected an error")
        } catch (e: IOException) {
            // Not signed in.
        }
        val down = Fakes().apply { server = { throw HttpStatusException(502, "https://music.example.com/rest/getLyricsBySongId") } }
        try {
            repository(down).lookup(serverSong)
            fail("Expected an error")
        } catch (e: HttpStatusException) {
            assertEquals(502, e.code)
        }
    }

    @Test
    fun cancellingALookupCancelsTheRequest() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val cancelled = AtomicBoolean(false)
        val f = Fakes().apply {
            lrclib = {
                started.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    cancelled.set(true)
                }
            }
        }
        val repo = repository(f)
        val lookup = async { repo.lookup(youtube) }
        started.await()
        lookup.cancel()
        try {
            lookup.await()
            fail("Expected the lookup to be cancelled")
        } catch (e: CancellationException) {
            // As it should.
        }
        yield()
        assertTrue(cancelled.get())
        // Nothing was remembered: the next lookup asks again.
        f.lrclib = { json("lrclib-search-never-gonna.json") }
        assertNotNull(repo.lookup(youtube))
        assertEquals(2, f.lrclibUrls.size)
    }
}
