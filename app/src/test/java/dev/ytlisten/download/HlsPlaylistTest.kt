package dev.ytlisten.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class HlsPlaylistTest {
    private val url = "https://cdn.example/a/playlist.m3u8?sig=1"
    private fun parse(body: String) = HlsPlaylist.parse(url, "#EXTM3U\n$body")

    @Test fun listsInitThenSegments() {
        assertEquals(
            listOf("https://cdn.example/a/init.mp4?x=1", "https://cdn.example/a/0.m4s", "https://other.example/1.m4s?Policy=a~b"),
            parse("#EXT-X-KEY:METHOD=NONE\n#EXT-X-MAP:URI=\"init.mp4?x=1\"\n#EXTINF:9.9,\n0.m4s\n#EXTINF:3,\nhttps://other.example/1.m4s?Policy=a~b\n#EXT-X-ENDLIST\n"),
        )
    }

    @Test fun refusesWhatItCantSaveWhole() {
        listOf(
            "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://x\"\n#EXTINF:1,\n0.m4s\n#EXT-X-ENDLIST",
            "#EXT-X-STREAM-INF:BANDWIDTH=1\nv.m3u8\n#EXT-X-ENDLIST",
            "#EXTINF:1,\n#EXT-X-BYTERANGE:10@0\n0.m4s\n#EXT-X-ENDLIST",
            "#EXT-X-SKIP:SKIPPED-SEGMENTS=2\n#EXTINF:1,\n2.m4s\n#EXT-X-ENDLIST",
            "#EXTINF:1,\n#EXT-X-GAP\n0.m4s\n#EXTINF:1,\n1.m4s\n#EXT-X-ENDLIST",
            "#EXTINF:1,\n#EXTINF:1,\n1.m4s\n#EXT-X-ENDLIST",
            "#EXTINF:1,\n0.m4s\n#EXTINF:1,\n#EXT-X-ENDLIST",
            "#EXTINF:1,\n0.m4s",
            "#EXT-X-ENDLIST",
        ).forEach { body -> assertThrows(body, IOException::class.java) { parse(body) } }
        assertThrows(IOException::class.java) { HlsPlaylist.parse(url, "<html>") }
    }
}
