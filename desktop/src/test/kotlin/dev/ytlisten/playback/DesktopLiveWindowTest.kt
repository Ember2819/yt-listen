package dev.ytlisten.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopLiveWindowTest {
    private fun playlist(first: Int, count: Int, seconds: Int = 5, each: (Int) -> String = { "" }) = buildString {
        append("#EXTM3U\n#EXT-X-TARGETDURATION:$seconds\n#EXT-X-MEDIA-SEQUENCE:$first\n#EXT-X-DISCONTINUITY-SEQUENCE:40\n")
        for (i in first until first + count) append("${each(i)}#EXTINF:$seconds.0,\ns$i.ts\n")
    }
    private fun segments(text: String) = text.lines().filter { it.endsWith(".ts") }

    @Test fun startsAFewSegmentsBehindAndNeverServesEarlierOnes() {
        val live = DesktopLiveWindow(0)
        val start = live.trim(playlist(100, 720), now = 1_000_000)
        assertEquals(listOf("s817.ts", "s818.ts", "s819.ts"), segments(start))
        assertTrue("#EXT-X-MEDIA-SEQUENCE:817" in start)
        assertEquals(985_000L, live.startedAt)
        assertEquals(3_600_000L, live.lengthMs)

        assertEquals(listOf("s817.ts", "s818.ts", "s819.ts", "s820.ts"), segments(live.trim(playlist(101, 720), now = 1_005_000)))
        assertEquals(985_000L, live.startedAt)
        // It has been on for longer than it goes back.
        assertEquals("s900.ts", segments(live.trim(playlist(900, 720), now = 5_000_000)).first())
    }

    @Test fun goesBackToTheSegmentThatWasPlaying() {
        val live = DesktopLiveWindow(62_000)
        assertEquals("s807.ts", segments(live.trim(playlist(100, 720), now = 1_000_000)).first())
        assertEquals(935_000L, live.startedAt)
        // Short segments still leave something to go on.
        assertEquals(10, segments(DesktopLiveWindow(0).trim(playlist(1, 100, seconds = 1))).size)
        // As far as it goes.
        assertEquals("s1.ts", segments(DesktopLiveWindow(999_000).trim(playlist(1, 4))).first())
    }

    @Test fun keepsWhatStillAppliesFromTheSegmentsLeftOut() {
        val text = DesktopLiveWindow(0).trim(playlist(0, 20) { i ->
            (if (i % 2 == 0) "#EXT-X-DISCONTINUITY\n" else "") + (if (i == 4) "#EXT-X-MAP:URI=\"init.mp4\"\n" else "")
        } + "#EXT-X-ENDLIST\n")
        assertEquals(listOf("s17.ts", "s18.ts", "s19.ts"), segments(text))
        assertTrue(text.indexOf("init.mp4") in 0 until text.indexOf("s17.ts"))
        assertTrue("#EXT-X-DISCONTINUITY-SEQUENCE:49" in text)
        assertTrue(text.trimEnd().endsWith("#EXT-X-ENDLIST"))
        assertFalse("s16" in text)
    }
}
