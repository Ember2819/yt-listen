package dev.ytlisten.extract

import dev.ytlisten.core.SpotifyKind
import dev.ytlisten.core.VideoItem
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Offline Spotify link parsing tests. */
class SpotifyLinksTest {
    private val id = "4cOdK2wGLETKBW3PvgPWqT"

    @Test fun pages() {
        listOf(
            "https://open.spotify.com/track/$id",
            "https://open.spotify.com/track/$id?si=1a2b3c4d5e6f",
            "open.spotify.com/track/$id",
            "https://open.spotify.com/intl-de/track/$id",
            "https://open.spotify.com/intl-pt-br/track/$id?si=x",
            "https://open.spotify.com/embed/track/$id",
            "https://play.spotify.com/track/$id",
            "spotify:track:$id",
            "Never Gonna Give You Up by Rick Astley https://open.spotify.com/track/$id?si=abc",
        ).forEach { assertEquals(it, SpotifyLinks.Ref(SpotifyKind.TRACK, id), SpotifyLinks.parse(it)) }

        assertEquals(SpotifyKind.ALBUM, SpotifyLinks.parse("https://open.spotify.com/album/4aawyAB9vmqN3uQ7FjRGTy")?.kind)
        assertEquals(SpotifyKind.PLAYLIST, SpotifyLinks.parse("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=z")?.kind)
        assertEquals(SpotifyKind.PLAYLIST, SpotifyLinks.parse("https://open.spotify.com/user/spotify/playlist/37i9dQZF1DXcBWIGoYBM5M")?.kind)
        assertEquals(SpotifyKind.ARTIST, SpotifyLinks.parse("spotify:artist:0gxyHStUsqpMadRV0Di1Qt")?.kind)
        assertEquals("https://open.spotify.com/embed/album/4aawyAB9vmqN3uQ7FjRGTy", SpotifyLinks.parse("spotify:album:4aawyAB9vmqN3uQ7FjRGTy")?.embedUrl)
    }

    @Test fun shortLinks() {
        assertNull(SpotifyLinks.parse("https://spotify.link/abcDEF123"))
        assertEquals("https://spotify.link/abcDEF123", SpotifyLinks.shortLink("listen: spotify.link/abcDEF123"))
        assertEquals("https://spotify.link/abcDEF123", SpotifyLinks.find("listen: https://spotify.link/abcDEF123."))
    }

    @Test fun notSpotify() {
        assertNull(SpotifyLinks.parse("https://open.spotify.com/episode/$id")) // podcasts have no YouTube twin
        assertNull(SpotifyLinks.parse("https://open.spotify.com/track/tooShort"))
        assertNull(SpotifyLinks.parse("https://open.spotify.com/track/${id}X")) // 23 characters is not an id
        assertNull(SpotifyLinks.parse("https://example.com/track/$id"))
        assertNull(SpotifyLinks.find("https://youtu.be/dQw4w9WgXcQ"))
        assertNull(SpotifyLinks.find("spotify playlist ideas"))
    }

    @Test fun findReturnsTheLinkAsWritten() {
        assertEquals("https://open.spotify.com/track/$id?si=abc", SpotifyLinks.find("Listen to this: https://open.spotify.com/track/$id?si=abc!"))
    }
}

/** Parses trimmed copies of real embed pages, so a change in Spotify's page shape shows up here first. */
class SpotifyEmbedTest {
    private fun page(entity: String) =
        """<html><head></head><body><script id="__NEXT_DATA__" type="application/json">""" +
            """{"props":{"pageProps":{"state":{"data":{"entity":$entity}}}}}</script></body></html>"""

    @Test fun track() {
        val e = SpotifyClient.parseEmbed(
            page("""{"type":"track","name":"Never Gonna Give You Up","artists":[{"name":"Rick Astley","uri":"spotify:artist:0gx"}],"duration":213560}"""),
        )
        assertEquals(SpotifyEntity(SpotifyKind.TRACK, "Never Gonna Give You Up", listOf(SpotifyTrack("Never Gonna Give You Up", listOf("Rick Astley"), 213560))), e)
    }

    @Test fun playlistSplitsArtistsAndSkipsEpisodes() {
        val e = SpotifyClient.parseEmbed(
            page(
                """{"type":"playlist","name":"Mix","trackList":[
                {"title":"Global Warming (feat. Sensato)","subtitle":"Pitbull, Sensato","duration":85400,"entityType":"track"},
                {"title":"Some Episode","subtitle":"A Podcast","duration":3600000,"entityType":"episode"},
                {"title":"Solo","subtitle":"Artist","duration":1000}
                ]}""",
            ),
        )
        assertEquals(SpotifyKind.PLAYLIST, e?.kind)
        assertEquals("Mix", e?.name)
        assertEquals(
            listOf(
                SpotifyTrack("Global Warming (feat. Sensato)", listOf("Pitbull", "Sensato"), 85400),
                SpotifyTrack("Solo", listOf("Artist"), 1000),
            ),
            e?.tracks,
        )
    }

    @Test fun pagesWithoutDataAreNull() {
        assertNull(SpotifyClient.parseEmbed("<html>Page not found</html>"))
        assertNull(SpotifyClient.parseEmbed(page("""{"type":"episode","name":"x"}""")))
        assertNull(SpotifyClient.parseEmbed("""<script id="__NEXT_DATA__" type="application/json">{"props":{}}</script>"""))
    }
}

class SpotifyMatcherTest {
    private val song = SpotifyTrack("Never Gonna Give You Up", listOf("Rick Astley"), 213_560)

    private fun video(title: String, channel: String, sec: Long, live: Boolean = false) =
        VideoItem(id = title.hashCode().toString(), title = title, channelName = channel, channelId = null, durationSec = sec, thumbnailUrl = null, isLive = live)

    private val topic = video("Never Gonna Give You Up", "Rick Astley - Topic", 214)
    private val official = video("Rick Astley - Never Gonna Give You Up (Official Music Video)", "Rick Astley", 213)
    private val vevo = video("Never Gonna Give You Up", "RickAstleyVEVO", 213)
    private val live = video("Rick Astley - Never Gonna Give You Up (Live at Glastonbury)", "Rick Astley", 260)
    private val cover = video("Never Gonna Give You Up - Rick Astley (piano cover)", "Some Pianist", 214)
    private val sped = video("Rick Astley - Never Gonna Give You Up (sped up)", "speedy", 170)
    private val otherSong = video("Rick Astley - Together Forever (Official Video)", "Rick Astley", 213)
    private val stream = video("Rick Astley - Never Gonna Give You Up", "Rick Astley", -1, live = true)

    @Test fun picksTheOriginalRecording() {
        assertEquals(topic, SpotifyMatcher.best(song, listOf(live, cover, sped, otherSong, topic, official)))
        assertEquals(official, SpotifyMatcher.best(song, listOf(live, cover, sped, otherSong, official)))
    }

    @Test fun vevoChannelsCountAsTheArtist() {
        assertTrue(SpotifyMatcher.score(song, vevo)!! > SpotifyMatcher.score(song, video("Never Gonna Give You Up", "Fan uploads", 213))!!)
    }

    @Test fun rejectsOtherSongsVariantsAndLiveStreams() {
        assertNull(SpotifyMatcher.best(song, listOf(otherSong)))
        assertNull(SpotifyMatcher.best(song, listOf(stream)))
        assertNull(SpotifyMatcher.best(song, listOf(sped)))
        assertNull(SpotifyMatcher.best(song, emptyList()))
    }

    @Test fun variantsWinWhenTheSongIsThatVariant() {
        val liveSong = SpotifyTrack("Never Gonna Give You Up - Live at Glastonbury", listOf("Rick Astley"), 260_000)
        assertEquals(live, SpotifyMatcher.best(liveSong, listOf(official, live)))
    }

    @Test fun editionNotesAndFeaturesAreIgnored() {
        assertEquals("Never Gonna Give You Up", SpotifyMatcher.coreTitle("Never Gonna Give You Up - 2022 Remaster"))
        assertEquals("Global Warming", SpotifyMatcher.coreTitle("Global Warming (feat. Sensato)"))
        assertEquals("Song (Live)", SpotifyMatcher.coreTitle("Song (Live)"))
        assertEquals("Pitbull Sensato Global Warming", SpotifyMatcher.query(SpotifyTrack("Global Warming (feat. Sensato)", listOf("Pitbull", "Sensato"), 1)))

        val remaster = SpotifyTrack("Never Gonna Give You Up - 2022 Remaster", listOf("Rick Astley"), 213_560)
        assertEquals(topic, SpotifyMatcher.best(remaster, listOf(cover, topic)))
    }

    @Test fun remixWordsDoNotMakeAnotherSongMatch() {
        val remix = SpotifyTrack("International Love (feat. Chris Brown) - Jump Smokers Extended Mix", listOf("Pitbull", "Chris Brown", "Jump Smokers"), 309_000)
        val other = video("DJ Got Us Fallin' In Love (Jump Smokers Club Mix) (feat. Pitbull)", "Usher", 314)
        val right = video("Pitbull - International Love ft. Chris Brown (Jump Smokers Extended Mix)", "PitbullVEVO", 309)
        assertEquals("International Love", SpotifyMatcher.mainTitle(remix.title))
        assertNull(SpotifyMatcher.best(remix, listOf(other)))
        assertEquals(right, SpotifyMatcher.best(remix, listOf(other, right)))
    }

    @Test fun nonLatinTitles() {
        val jp = SpotifyTrack("夜に駆ける", listOf("YOASOBI"), 261_000)
        val mv = video("YOASOBI「夜に駆ける」 Official Music Video", "Ayase / YOASOBI", 261)
        assertEquals(mv, SpotifyMatcher.best(jp, listOf(mv)))
        assertEquals(setOf("beyonce", "halo"), SpotifyMatcher.tokens("Beyoncé - Halo"))
    }
}

/** Hits Spotify and YouTube. Run with `YTLISTEN_LIVE=1 ./gradlew :app:testDebugUnitTest --tests '*SpotifyLiveTest*'`. */
class SpotifyLiveTest {
    private fun live() = assumeTrue("set YTLISTEN_LIVE=1 to run live network tests", System.getenv("YTLISTEN_LIVE") == "1")

    @Test fun embedPagesStillCarrySongLists() = runBlocking {
        live()
        val client = SpotifyClient()
        val track = client.fetch(SpotifyLinks.Ref(SpotifyKind.TRACK, "4cOdK2wGLETKBW3PvgPWqT"))
        assertEquals("Never Gonna Give You Up", track.name)
        assertEquals(listOf("Rick Astley"), track.tracks.single().artists)
        assertTrue(track.tracks.single().durationMs in 200_000..230_000)
        val album = client.fetch(SpotifyLinks.Ref(SpotifyKind.ALBUM, "4aawyAB9vmqN3uQ7FjRGTy"))
        assertTrue("album songs: ${album.tracks.size}", album.tracks.size > 10)
    }

    @Test fun youtubeMusicFindsTheSong() = runBlocking {
        live()
        val song = SpotifyTrack("Never Gonna Give You Up", listOf("Rick Astley"), 213_560)
        val match = SpotifyMatcher.best(song, NewPipeBackend().musicSongs(SpotifyMatcher.query(song)))
        assertNotNull(match)
        println("matched: ${match?.title} · ${match?.channelName} · ${match?.durationSec}s · ${match?.id}")
    }
}
