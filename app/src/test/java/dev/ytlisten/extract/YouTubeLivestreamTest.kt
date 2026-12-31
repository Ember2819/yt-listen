package dev.ytlisten.extract

import dev.ytlisten.core.AudioQuality
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.extractor.localization.DateWrapper
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType

class YouTubeLivestreamTest {
    private val now = Instant.parse("2026-12-30T12:00:00Z")

    @Test fun livestreamsHaveTheirSoundOnItsOwn() {
        val text = """
            #EXTM3U
            #EXT-X-INDEPENDENT-SEGMENTS
            #EXT-X-MEDIA:URI="https://manifest.example/itag/233/playlist/index.m3u8",TYPE=AUDIO,GROUP-ID="233",NAME="Default",DEFAULT=YES,AUTOSELECT=YES
            #EXT-X-MEDIA:URI="https://manifest.example/itag/234/playlist/index.m3u8",TYPE=AUDIO,GROUP-ID="234",NAME="Default",DEFAULT=YES,AUTOSELECT=YES
            #EXT-X-STREAM-INF:BANDWIDTH=290288,CODECS="avc1.42C00B,mp4a.40.5",RESOLUTION=256x144,AUDIO="233"
            https://manifest.example/itag/91/playlist/index.m3u8
        """.trimIndent()
        fun pick(quality: AudioQuality) = HlsMaster.pick("https://manifest.example/hls_variant/file/index.m3u8", text, quality)
        assertEquals(HlsMaster.Choice("https://manifest.example/itag/234/playlist/index.m3u8", 128_000, false), pick(AudioQuality.BEST))
        assertEquals(128_000, pick(AudioQuality.BALANCED)?.bitrate)
        assertEquals(HlsMaster.Choice("https://manifest.example/itag/233/playlist/index.m3u8", 48_000, false), pick(AudioQuality.DATA_SAVER))
    }

    @Test fun playlistAddressesSayWhenTheyExpireInTheirPath() {
        val stream = ResolvedStream("https://manifest.example/api/manifest/hls_playlist/expire/1798713297/ei/x/playlist/index.m3u8",
            "audio/mp4", "m4a", 0, -1, emptyMap(), "YouTube", "YouTube", isHls = true)
        assertEquals(1_798_713_297_000L - 5 * 60_000, stream.expiresAt)
        assertEquals(1_798_713_297_000L - 5 * 60_000, stream.copy(url = "https://r.example/videoplayback?a=1&expire=1798713297").expiresAt)
    }

    @Test fun onlyStreamsStillToComeAreLeftOut() {
        fun item(type: StreamType, length: Long, date: Instant?) = StreamInfoItem(0, "https://www.youtube.com/watch?v=4xDzrJKXOOY", "Stream", type).apply {
            duration = length
            uploadDate = date?.let { DateWrapper(it.atOffset(ZoneOffset.UTC)) }
        }
        assertTrue(item(StreamType.VIDEO_STREAM, -1, now.plusSeconds(3600)).isScheduled(now))
        assertFalse(item(StreamType.LIVE_STREAM, -1, null).isScheduled(now))
        assertFalse(item(StreamType.VIDEO_STREAM, 5400, now.minusSeconds(86_400)).isScheduled(now))
        // Late to start, or just ended.
        assertFalse(item(StreamType.VIDEO_STREAM, -1, now.minusSeconds(60)).isScheduled(now))
    }

    @Test fun pipedDatesAStreamStillToComeInTheFuture() {
        fun scheduled(json: String) = PipedBackend.isScheduled(Http.json.parseToJsonElement(json).jsonObject, now.toEpochMilli())
        assertTrue(scheduled("""{"duration":-1,"uploaded":${now.toEpochMilli() + 60_000}}"""))
        assertFalse(scheduled("""{"duration":-1,"uploaded":-1}"""))
        assertFalse(scheduled("""{"duration":5400,"uploaded":${now.toEpochMilli() - 60_000}}"""))
    }
}
