package dev.ytlisten.extract

import dev.ytlisten.core.AudioQuality
import dev.ytlisten.core.MusicLinkKind
import dev.ytlisten.core.MusicService
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Offline: which service a piece of text links to. */
class MusicLinksTest {
    @Test fun firstLinkInTheTextWins() {
        assertEquals(
            MusicService.SOUNDCLOUD to "https://soundcloud.com/artist/song",
            MusicLinks.findWithService("try https://soundcloud.com/artist/song or https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT"),
        )
        assertEquals(MusicService.PANDORA, MusicLinks.findWithService("https://www.pandora.com/playlist/PL:562949965221902:1749433530")?.first)
        assertEquals(MusicService.SPOTIFY, MusicLinks.findWithService("spotify:track:4cOdK2wGLETKBW3PvgPWqT")?.first)
    }

    @Test fun ordinaryTextAndYouTubeAreNotMusicLinks() {
        listOf(
            null, "", "soundcloud remixes", "pandora radio", "https://youtu.be/dQw4w9WgXcQ",
            "https://soundcloud.com/discover", "https://www.pandora.com/station/play/1905171527744266012",
        ).forEach { assertNull(it, MusicLinks.find(it)) }
    }
}

class SoundCloudLinksTest {
    @Test fun pages() {
        fun ref(text: String) = SoundCloudLinks.parse(text)
        val track = SoundCloudLinks.Ref(MusicLinkKind.TRACK, "https://soundcloud.com/rick-astley-official/never-gonna-give-you-up")
        assertEquals(track, ref("https://soundcloud.com/rick-astley-official/never-gonna-give-you-up"))
        assertEquals(track, ref("https://m.soundcloud.com/rick-astley-official/never-gonna-give-you-up?utm_source=clipboard&si=abc"))
        assertEquals(track, ref("Listen: soundcloud.com/rick-astley-official/never-gonna-give-you-up."))
        assertEquals(
            SoundCloudLinks.Ref(MusicLinkKind.PLAYLIST, "https://soundcloud.com/rick-astley-official/sets/whenever-you-need-somebody-2"),
            ref("https://soundcloud.com/rick-astley-official/sets/whenever-you-need-somebody-2?si=1"),
        )
        val artist = SoundCloudLinks.Ref(MusicLinkKind.ARTIST, "https://soundcloud.com/rick-astley-official")
        assertEquals(artist, ref("https://soundcloud.com/rick-astley-official"))
        assertEquals(artist, ref("https://soundcloud.com/rick-astley-official/tracks"))
        assertEquals(artist, ref("https://soundcloud.com/rick-astley-official/popular-tracks"))
    }

    @Test fun notSongLists() {
        listOf(
            "https://soundcloud.com/discover",
            "https://soundcloud.com/search?q=rick",
            "https://soundcloud.com/rick-astley-official/likes",
            "https://soundcloud.com/rick-astley-official/reposts",
            "https://soundcloud.com/rick-astley-official/sets",
            "https://soundcloud.com/rick-astley-official/secret-song/s-AbCdEf", // private share links aren't readable
            "https://example.com/soundcloud.com",
        ).forEach { assertNull(it, SoundCloudLinks.parse(it)) }
    }

    @Test fun shortLinks() {
        assertNull(SoundCloudLinks.parse("https://on.soundcloud.com/AbC123"))
        assertEquals("https://on.soundcloud.com/AbC123", SoundCloudLinks.shortLink("hear this on.soundcloud.com/AbC123"))
        assertEquals("https://on.soundcloud.com/AbC123", SoundCloudLinks.find("hear this https://on.soundcloud.com/AbC123!"))
    }

    @Test fun uploadsBecomeSongs() {
        // The artist's own upload.
        assertEquals(MusicTrack("Never Gonna Give You Up", listOf("Rick Astley"), 213_000), SoundCloudLinks.track("Never Gonna Give You Up", "Rick Astley", 213))
        // "Uploader - Title" from the artist themselves.
        assertEquals(MusicTrack("Hero", listOf("Pegboard Nerds"), -1), SoundCloudLinks.track("Pegboard Nerds - Hero", "Pegboard Nerds", 0))
        // A label's upload names the artist first.
        assertEquals(MusicTrack("Hero", listOf("Pegboard Nerds"), 240_000), SoundCloudLinks.track("Pegboard Nerds - Hero", "Monstercat", 240))
        // A version note after the dash stays part of the title.
        assertEquals(
            MusicTrack("Never Gonna Give You Up - Pianoforte Version", listOf("Rick Astley"), 200_000),
            SoundCloudLinks.track("Never Gonna Give You Up - Pianoforte Version", "Rick Astley", 200),
        )
    }
}

class PandoraTest {
    @Test fun links() {
        val track = "https://www.pandora.com/artist/rick-astley/3-originals/it-would-take-a-strong-strong-man/TRJpzjrg2gdh4vX"
        assertEquals(PandoraLinks.Ref(MusicLinkKind.TRACK, track), PandoraLinks.parse("$track?part=ug&corr=1"))
        assertEquals(PandoraLinks.Ref(MusicLinkKind.TRACK, track), PandoraLinks.parse("Check this out: ${track.removePrefix("https://www.")}."))
        assertEquals(MusicLinkKind.ALBUM, PandoraLinks.parse("https://www.pandora.com/artist/rick-astley/3-originals/ALq7vf6xVpJtgmm")?.kind)
        assertEquals(MusicLinkKind.ARTIST, PandoraLinks.parse("https://www.pandora.com/artist/sza/ARlwggXgwmp2hnq")?.kind)
        assertEquals(
            PandoraLinks.Ref(MusicLinkKind.PLAYLIST, "https://www.pandora.com/playlist/PL:562949965221902:1749433530"),
            PandoraLinks.parse("https://pandora.com/playlist/PL:562949965221902:1749433530?shared=1"),
        )
        // Pandora ids start with an upper-case TR, AL or AR: a slug that starts with "tr" isn't one.
        assertEquals(MusicLinkKind.ALBUM, PandoraLinks.parse("https://www.pandora.com/artist/x/trustfall/ALq7vf6xVpJtgmm")?.kind)
        assertNull(PandoraLinks.parse("https://www.pandora.com/artist/x/trustfall"))
        assertNull(PandoraLinks.parse("https://www.pandora.com/station/play/1905171527744266012"))
        assertNull(PandoraLinks.parse("https://www.pandora.com/podcast/inside-the-studio/PC:8069"))
        assertEquals("https://pandora.app.link/AbCd123", PandoraLinks.shortLink("pandora.app.link/AbCd123"))
    }

    /** Trimmed copies of real pages' `window._store` data, so a change in Pandora's page shape shows up here first. */
    private fun page(store: String) =
        """<html><body><script>window.__CONFIG__ = {"a":"}"};   window._store = $store;   window.assetPath = "x";</script></body></html>"""

    @Test fun album() {
        val e = PandoraClient.parsePage(
            page(
                """{"v4/catalog/annotateObjects":[{"AL:784174":{"name":"3 Originals","duration":7447,"tracks":["TR:7112458","TR:7112444","TR:7112442"],"artistName":"Rick Astley","pandoraId":"AL:784174","type":"AL"},"TR:7112458":{"name":"Never Gonna Give You Up","duration":215,"durationMillis":214700,"artistName":"Rick Astley","pandoraId":"TR:7112458","type":"TR"},"TR:7112444":{"name":"Whenever You Need Somebody","duration":235,"durationMillis":235100,"artistName":"Rick Astley","pandoraId":"TR:7112444","type":"TR"}}],"v4/catalog/getDetails":[{"annotations":{"TR:7112442":{"name":"Together Forever","duration":206,"artistName":"Rick Astley","pandoraId":"TR:7112442","type":"TR"}},"albumDetails":{"pandoraId":"AL:784174"}}]}""",
            ),
            MusicLinkKind.ALBUM,
        )
        assertEquals(
            MusicEntity(
                MusicLinkKind.ALBUM, "3 Originals",
                listOf(
                    MusicTrack("Never Gonna Give You Up", listOf("Rick Astley"), 214_700),
                    MusicTrack("Whenever You Need Somebody", listOf("Rick Astley"), 235_100),
                    MusicTrack("Together Forever", listOf("Rick Astley"), 206_000),
                ),
            ),
            e,
        )
    }

    @Test fun playlist() {
        val e = PandoraClient.parsePage(
            page(
                """{"v7/playlists/getTracks":[{"name":"Top Pop Hits","totalTracks":40,"tracks":[{"pandoraId":"TR:123400055","trackPandoraId":"TR:123400055","duration":178},{"pandoraId":"TR:124633018","trackPandoraId":"TR:124633018","duration":175}],"annotations":{"TR:123400055":{"name":"I Had Some Help (feat. Morgan Wallen)","duration":178,"durationMillis":178200,"artistName":"Post Malone","pandoraId":"TR:123400055","type":"TR"},"TR:124633018":{"name":"Espresso","duration":175,"durationMillis":175450,"artistName":"Sabrina Carpenter","pandoraId":"TR:124633018","type":"TR"}}}]}""",
            ),
            MusicLinkKind.PLAYLIST,
        )
        assertEquals("Top Pop Hits", e?.name)
        assertEquals(
            listOf(
                MusicTrack("I Had Some Help (feat. Morgan Wallen)", listOf("Post Malone"), 178_200),
                MusicTrack("Espresso", listOf("Sabrina Carpenter"), 175_450),
            ),
            e?.tracks,
        )
    }

    @Test fun artistTopTracksAndSong() {
        val store = """{"v4/catalog/annotateObjects":[{"AR:427187":{"name":"SZA","pandoraId":"AR:427187","type":"AR"},"TR:145267586":{"name":"Snooze","duration":202,"durationMillis":201750,"artistName":"SZA","pandoraId":"TR:145267586","type":"TR"},"TR:69690542":{"name":"The Weekend","duration":272,"durationMillis":272180,"artistName":"SZA","pandoraId":"TR:69690542","type":"TR"}}],"v4/catalog/getDetails":[{"artistDetails":{"pandoraId":"AR:427187","topTracks":["TR:145267586","TR:69690542"]},"trackDetails":{"pandoraId":"TR:69690542"}}]}"""
        val artist = PandoraClient.parsePage(page(store), MusicLinkKind.ARTIST)
        assertEquals("SZA", artist?.name)
        assertEquals(listOf("Snooze", "The Weekend"), artist?.tracks?.map { it.title })
        val song = PandoraClient.parsePage(page(store), MusicLinkKind.TRACK)
        assertEquals(MusicEntity(MusicLinkKind.TRACK, "The Weekend", listOf(MusicTrack("The Weekend", listOf("SZA"), 272_180))), song)
    }

    @Test fun pagesWithoutDataAreNull() {
        assertNull(PandoraClient.parsePage("<html>Pandora is not available in your country</html>", MusicLinkKind.ALBUM))
        assertNull(PandoraClient.parsePage(page("{}"), MusicLinkKind.ALBUM))
        assertNull(PandoraClient.parsePage(page("{}"), MusicLinkKind.PLAYLIST))
    }

    @Test fun jsonObjectAtSkipsBracesInStrings() {
        val s = """x = {"a":"} { ]","b":{"c":[1,2]}}; y"""
        assertEquals("""{"a":"} { ]","b":{"c":[1,2]}}""", PandoraClient.jsonObjectAt(s, 4))
        assertNull(PandoraClient.jsonObjectAt("""{"unclosed":1""", 0))
    }
}

/**
 * Hits SoundCloud, Pandora and YouTube. Run with
 * `YTLISTEN_LIVE=1 ./gradlew :app:testDebugUnitTest --tests '*MusicLinksLiveTest*'`. Pandora only answers in the US.
 */
class MusicLinksLiveTest {
    private fun live() = assumeTrue("set YTLISTEN_LIVE=1 to run live network tests", System.getenv("YTLISTEN_LIVE") == "1")

    @Test fun soundCloudSet() = runBlocking {
        live()
        val set = SoundCloudClient().fetch("https://soundcloud.com/rick-astley-official/sets/whenever-you-need-somebody-2")
        assertTrue("set songs: ${set.tracks.size}", set.tracks.size > 10)
        assertTrue(set.tracks.all { it.title.isNotBlank() && it.durationMs > 0 })
    }

    @Test fun soundCloudTrackStreams() = runBlocking {
        live()
        val song = SoundCloudClient().fetch("https://soundcloud.com/forss/flickermood").tracks.single()
        val stream = SoundCloudBackend().resolve(song.soundCloudId!!, AudioQuality.BEST)
        println("SOUNDCLOUD: ${stream.ext} ${stream.bitrate}bps hls=${stream.isHls}")
        assertTrue(stream.url.startsWith("https://"))
    }

    @Test fun pandoraAlbum() = runBlocking {
        live()
        val album = PandoraClient().fetch("https://www.pandora.com/artist/rick-astley/3-originals/ALq7vf6xVpJtgmm")
        assertEquals("3 Originals", album.name)
        assertTrue("album songs: ${album.tracks.size}", album.tracks.size > 20)
    }

    @Test fun pandoraSongMatchesOnYouTube() = runBlocking {
        live()
        val song = PandoraClient().fetch("https://www.pandora.com/artist/rick-astley/3-originals/it-would-take-a-strong-strong-man/TRJpzjrg2gdh4vX").tracks.single()
        assertNotNull(TrackMatcher.best(song, NewPipeBackend().musicSongs(TrackMatcher.query(song))))
    }
}
