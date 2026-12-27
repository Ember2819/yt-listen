package dev.ytlisten.playback

import dev.ytlisten.data.PlaylistEntity
import dev.ytlisten.data.SearchableTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackSearchTest {
    private val tracks = listOf(
        SearchableTrack("live", "North Shore — First Light (Live)", "Festival"),
        SearchableTrack("studio", "First Light", "North Shore - Topic"),
        SearchableTrack("other", "First Light", "An Ocean"),
        SearchableTrack("unrelated", "Moonlight", "North Shore"),
    )
    private val playlists = listOf(PlaylistEntity(10, "First Light", 0), PlaylistEntity(11, "Road Trip", 1))

    @Test fun emptySpeechMeansResumeOnlyWhenNoDetailsAreGiven() {
        assertTrue(PlaybackSearch("  ").resume)
        assertFalse(PlaybackSearch("", artist = "North Shore").resume)
        assertFalse(PlaybackSearch("", playlist = "Road Trip").resume)
    }

    @Test fun exactTitlesRankAboveVersionsAndWordsStayWhole() {
        assertEquals(listOf("studio", "other", "live"), PlaybackSearch("FIRST-light").trackIds(tracks))
        assertEquals(listOf("live", "studio", "other"), PlaybackSearch("light").trackIds(tracks))
    }

    @Test fun canonicallyEquivalentTitlesMatchAndKeepExactTitlePriority() {
        val library = listOf(
            SearchableTrack("live", "Café del Mar (Live)", "Band"),
            SearchableTrack("studio", "Cafe\u0301 del Mar", "Band"),
            SearchableTrack("unaccented", "Cafe del Mar", "Band"),
        )
        assertEquals(listOf("studio", "live"), PlaybackSearch("CAFÉ — DEL MAR").trackIds(library))
    }

    @Test fun matchesSpokenTitleAndArtistEvenWhenAChannelIsALabel() {
        val request = PlaybackSearch("First light by North Shore")
        assertEquals(listOf("studio", "live"), request.trackIds(tracks))
        val detailed = PlaybackSearch("play a song", title = "First Light", artist = "North Shore")
        assertEquals(listOf("studio", "live"), detailed.trackIds(tracks))
    }

    @Test fun structuredFieldsMatchWholeWordsAndRecogniseArtistChannels() {
        val detailed = PlaybackSearch("a song", title = "Light", artist = "North Shore")
        assertEquals(listOf("live", "studio"), detailed.trackIds(tracks))
        val channels = listOf(
            SearchableTrack("artist", "Counting Stars", "OneRepublicVEVO"),
            SearchableTrack("other", "Counting Stars", "SomeoneRepublic"),
        )
        assertEquals(listOf("artist"), PlaybackSearch("", artist = "OneRepublic").trackIds(channels))
    }

    @Test fun canonicallyEquivalentArtistNamesMatchChannelAndTitleCredits() {
        val library = listOf(
            SearchableTrack("credit", "Beyoncé — Halo", "Label"),
            SearchableTrack("channel", "Halo", "BeyoncéVEVO"),
        )
        val request = PlaybackSearch("", title = "Halo", artist = "Beyonce\u0301")
        assertEquals(listOf("channel", "credit"), request.trackIds(library))
    }

    @Test fun playlistSelectionRespectsStructuredRequestsAndPreservesAnUnknownPlaylistAsAMiss() {
        assertEquals(11L, PlaybackSearch("road-trip").playlistId(playlists))
        assertEquals(11L, PlaybackSearch("play my playlist", playlist = "road trip").playlistId(playlists))
        assertNull(PlaybackSearch("First Light", title = "First Light").playlistId(playlists))
        assertTrue(PlaybackSearch("First Light", playlist = "Missing").trackIds(tracks).isEmpty())
    }

    @Test fun canonicallyEquivalentPlaylistNamesMatchAcrossPunctuation() {
        val library = listOf(PlaylistEntity(12, "Late-Night Cafe\u0301", 0))
        assertEquals(12L, PlaybackSearch("Late Night Café").playlistId(library))
    }

    @Test fun missesAndPunctuationDoNotSelectArbitraryTracks() {
        for (query in listOf("no match", "?", "   ", "by")) {
            assertTrue(PlaybackSearch(query).trackIds(tracks).isEmpty())
        }
    }

    @Test fun limitsBroadResultsAndPreservesRecencyWithinTies() {
        val many = (1..150).map { SearchableTrack("id$it", "Song $it", "Band") }
        assertEquals(many.take(100).map { it.id }, PlaybackSearch("Band").trackIds(many))
    }
}
