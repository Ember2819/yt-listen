package dev.ytlisten.extract

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Offline: which shared YouTube playlist a piece of text points at. */
class YouTubePlaylistLinksTest {
    private val list = "PLFgquLnL59a_GHI-Jk1l2m3n4o5p6q7r"
    private fun id(text: String) = YouTubeLinks.playlistId(text)

    @Test fun playlistLinksOnEveryYouTubeHost() {
        assertEquals(list, id("https://www.youtube.com/playlist?list=$list"))
        assertEquals(list, id("https://music.youtube.com/playlist?list=$list"))
        assertEquals(list, id("https://m.youtube.com/playlist?list=$list&si=abc"))
        assertEquals(list, id("youtube.com/playlist?list=$list"))
        assertEquals(list, id("https://youtube-nocookie.com/playlist?list=$list"))
    }

    @Test fun linkInsideSharedText() {
        assertEquals(list, id("Friday mix: https://www.youtube.com/playlist?list=$list enjoy!"))
        assertEquals(list, id("https://www.youtube.com/playlist?list=$list."))
        assertEquals(list, id("Check https://m.youtube.com/playlist?list=$list) it out"))
    }

    @Test fun watchLinksWithAListWhateverTheArgumentOrder() {
        assertEquals(list, id("https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=$list"))
        assertEquals(list, id("https://www.youtube.com/watch?list=$list&v=dQw4w9WgXcQ"))
        assertEquals(list, id("https://www.youtube.com/watch?list=$list"))
        assertEquals(list, id("https://www.youtube.com/watch?bad=v&list=$list"))
    }

    @Test fun shortLinks() {
        assertEquals(list, id("https://youtu.be/dQw4w9WgXcQ?list=$list"))
        assertEquals(list, id("https://youtu.be/dQw4w9WgXcQ?list=$list&si=abc"))
        assertNull(id("https://youtu.be/dQw4w9WgXcQ"))
    }

    @Test fun musicBrowseUnwrapsTheVLPrefix() {
        assertEquals(list, id("https://music.youtube.com/browse/VL$list"))
        assertNull(id("https://music.youtube.com/browse/UC1234567890123456789012")) // a channel, not a playlist
    }

    @Test fun firstYouTubeLinkCarryingAListWins() {
        assertEquals(list, id("https://youtu.be/dQw4w9WgXcQ and then https://www.youtube.com/playlist?list=$list"))
        assertEquals(list, id("https://soundcloud.com/artist/song https://www.youtube.com/playlist?list=$list"))
    }

    @Test fun urlEncodedIdsAreDecoded() {
        assertEquals("PLfoo_bar-baz", id("https://www.youtube.com/playlist?list=PLfoo%5Fbar%2Dbaz"))
    }

    @Test fun invalidIdsHostsAndTextsAreRejected() {
        listOf(
            "",
            "https://www.youtube.com/playlist", // no list argument
            "https://www.youtube.com/playlist?list=", // empty
            "https://www.youtube.com/playlist?list=abc/def", // wrong charset
            "https://www.youtube.com/playlist?list=x", // implausibly short
            "https://example.com/playlist?list=$list", // not YouTube
            "https://youtu.be/dQw4w9WgXcQ?list=x", // implausibly short
            "https://youtu.be/dQw4w9WgXcQ?list=with%20space", // space is not an id character
            "dQw4w9WgXcQ", // a bare video id is no playlist
            "@somehandle",
            "no link here at all",
        ).forEach { assertNull(it, id(it)) }
    }

    @Test fun parseStillResolvesTheVideoOfAWatchLinkThatAlsoHasAList() {
        assertEquals(
            YouTubeLinks.Parsed.Video("dQw4w9WgXcQ"),
            YouTubeLinks.parse("https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=$list"),
        )
    }
}
