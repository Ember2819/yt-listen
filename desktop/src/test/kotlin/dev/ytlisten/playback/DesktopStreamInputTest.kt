package dev.ytlisten.playback

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class DesktopStreamInputTest {
    @Test fun rewritesHlsResourceAddressesWithoutDisclosingUpstreamQueries() {
        val routes = DesktopStreamRoutes("/fixture/")
        val output = routes.rewrite(
            """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="test",NAME="Audio, alternate",URI="/audio?token=secret"
            #EXT-X-STREAM-INF:BANDWIDTH=64000,AUDIO="test"
            index.m3u8?token=other
            """.trimIndent(),
            "https://media.example/master.m3u8".toHttpUrl(),
        )
        assertFalse(output.contains("secret"))
        assertFalse(output.contains("other"))
        assertFalse(output.contains("media.example"))
        assertEquals(true, routes["/fixture/1.m3u8"]?.playlist)
        assertEquals("https://media.example/audio?token=secret", routes["/fixture/1.m3u8"]?.url.toString())
        assertEquals("https://media.example/index.m3u8?token=other", routes["/fixture/2.m3u8"]?.url.toString())
        assertNull(routes["/fixture/3.m3u8"])
    }

    @Test fun rejectsPrivilegedAndDowngradedPlaylistResources() {
        val base = "https://media.example/master.m3u8".toHttpUrl()
        for (resource in listOf("file:/private/key", "concat:private", "http://media.example/key")) {
            val input = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=$resource\n"
            assertThrows(IOException::class.java) { DesktopStreamRoutes("/fixture/").rewrite(input, base) }
        }
    }
}
