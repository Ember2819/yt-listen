package dev.ytlisten.extract

import dev.ytlisten.core.AudioQuality
import dev.ytlisten.core.SoundCloudId
import dev.ytlisten.core.sourceUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod

class SoundCloudStreamTest {
    private val video = "dQw4w9WgXcQ"
    private val other = "9bZkp7q19f0"
    private val track = "sc.forss.flickermood"

    @Test fun idsRoundTripThroughLinks() {
        assertEquals(track, SoundCloudLinks.trackId("https://soundcloud.com/Forss/flickermood?si=1"))
        assertEquals("https://soundcloud.com/forss/flickermood", sourceUrl(track))
        assertEquals("https://www.youtube.com/watch?v=$video", sourceUrl(video))
        assertFalse(YouTubeLinks.isVideoId("sc.ab.cdefg")) // 11 characters, like a video id
        assertTrue(SoundCloudId.isTrack("sc.ab.cdefg"))
        listOf(video, "sc.forss", "sc.a/b.c", "sc.a.b.c", "../x").forEach { assertFalse(it, SoundCloudId.isTrack(it)) }
        assertNull(SoundCloudId.of("a", "b".repeat(250)))
    }

    @Test fun onlyPublicTrackPagesHaveIds() {
        listOf(null, "https://soundcloud.com/forss", "https://soundcloud.com/forss/sets/soulhack", "https://soundcloud.com/forss/secret/s-AbC")
            .forEach { assertNull(it, SoundCloudLinks.trackId(it)) }
    }

    @Test fun mixedPlaylistKeepsNameAndOrder() {
        val ids = listOf(video, track, other, "sc.a.b")
        val text = "Road trip\n4 tracks · 12 min\n" + YouTubeLinks.playlistUrls(ids).joinToString("\n")
        assertEquals(YouTubeLinks.Collection("Road trip", ids), YouTubeLinks.collection(text))
    }

    @Test fun soundCloudOnlyPlaylistKeepsItsName() {
        val ids = listOf(track, "sc.a.b")
        val links = YouTubeLinks.playlistUrls(ids).joinToString("\n")
        assertEquals(YouTubeLinks.Collection("Mix", ids), YouTubeLinks.collection("Mix\n2 tracks\n$links"))
        assertEquals(YouTubeLinks.Collection(null, ids), YouTubeLinks.collection(links))
        assertNull(YouTubeLinks.collection("https://soundcloud.com/forss/flickermood"))
    }

    @Test fun sharingASingleSoundCloudTrackAsAPlaylistKeepsItsName() {
        val link = YouTubeLinks.playlistUrls(listOf(track)).single()
        assertEquals(YouTubeLinks.Collection("Mix", listOf(track)), YouTubeLinks.collection("Mix\n1 track · 4 min\n$link"))
        assertNull(YouTubeLinks.collection("Track title\n$link"))
    }

    private fun stream(format: MediaFormat, kbps: Int, delivery: DeliveryMethod) = AudioStream.Builder()
        .setId("$format$kbps$delivery").setContent("https://cdn.example/$format/$kbps/$delivery", true)
        .setMediaFormat(format).setAverageBitrate(kbps).setDeliveryMethod(delivery).build()

    @Test fun picksAPlayableStream() {
        val mp3Hls = stream(MediaFormat.MP3, 128, DeliveryMethod.HLS)
        val mp3 = stream(MediaFormat.MP3, 128, DeliveryMethod.PROGRESSIVE_HTTP)
        val aac = stream(MediaFormat.M4A, 160, DeliveryMethod.HLS)
        val opus = stream(MediaFormat.OPUS, 64, DeliveryMethod.HLS)
        fun pick(quality: AudioQuality, vararg s: AudioStream) = SoundCloudBackend.pick(s.toList(), quality)?.url
        assertEquals(aac.content, pick(AudioQuality.BEST, opus, mp3Hls, mp3, aac))
        assertEquals(mp3.content, pick(AudioQuality.BEST, mp3Hls, mp3))
        assertEquals(mp3.content, pick(AudioQuality.DATA_SAVER, opus, mp3Hls, mp3, aac))
        assertNull(pick(AudioQuality.BEST, opus))
    }
}
