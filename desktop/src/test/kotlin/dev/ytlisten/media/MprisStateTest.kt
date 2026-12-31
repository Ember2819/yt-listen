package dev.ytlisten.media

import dev.ytlisten.core.PlayerState
import dev.ytlisten.data.QueuedStream
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.types.Variant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MprisStateTest {
    @Test fun privateMetadataUsesOccurrenceAndOmitsServerDetails() {
        val track = QueuedStream("Private song", "Artist", 345).asTrack("nd.serverSong").toTrack().copy(
            thumbnailUrl = "https://private.local/cover?token=secret",
            localPath = "/private/username/song.wav",
        )
        val state = PlayerState(
            current = track,
            queue = listOf(track, track),
            currentIndex = 0,
            queueOccurrences = listOf(12, 13),
            durationMs = 345_000,
        )
        val first = metadata(state)
        assertEquals(setOf("mpris:trackid", "mpris:length", "xesam:artist", "xesam:title"), first.keys)
        assertEquals(DBusPath("$MPRIS_PATH/Track/12"), first.getValue("mpris:trackid").value)
        assertEquals(345_000_000L, first.getValue("mpris:length").value)
        assertEquals("o", first.getValue("mpris:trackid").sig)
        assertEquals("x", first.getValue("mpris:length").sig)
        assertEquals("as", first.getValue("xesam:artist").sig)
        assertEquals(DBusPath("$MPRIS_PATH/Track/13"), metadata(state.copy(currentIndex = 1)).getValue("mpris:trackid").value)
        assertTrue(state.hasSameMprisProperties(state.copy(positionMs = 123, bufferedMs = 456)))
        assertFalse(state.hasSameMprisProperties(state.copy(currentIndex = 1)))
    }

    @Test fun derivesPublicArtworkAndIgnoresTransientBuffersInStatus() {
        val track = QueuedStream("Song", "", -1).asTrack("videoFile01").toTrack().copy(
            thumbnailUrl = "https://custom.local/thumbnail?token=secret",
        )
        val state = PlayerState(current = track, currentIndex = 0, queueOccurrences = listOf(8), isBuffering = true)
        val art = metadata(state).getValue("mpris:artUrl").value
        assertEquals("https://i.ytimg.com/vi/videoFile01/hqdefault.jpg", art)
        assertFalse(metadata(state).containsKey("mpris:length"))
        assertEquals("Playing", state.mprisProperties(0.5f, false).getValue("PlaybackStatus").value)
        assertTrue(state.hasSameMprisProperties(state.copy(isBuffering = false, isPlaying = true)))
        assertEquals("Stopped", state.copy(isBuffering = false).mprisProperties(0.5f, true).getValue("PlaybackStatus").value)
    }

    @Test fun opensOnlySupportedWholeUris() {
        val video = "https://www.youtube.com/watch?v=videoFile01"
        val sharedQueue = "https://www.youtube.com/watch_videos?video_ids=videoFile01"
        val spotify = "spotify:track:0123456789012345678901"
        assertEquals(video, mprisOpenLink(video))
        assertEquals(sharedQueue, mprisOpenLink(sharedQueue))
        assertEquals(spotify, mprisOpenLink(spotify))
        assertEquals("https://on.soundcloud.com/a0B1", mprisOpenLink("https://on.soundcloud.com/a0B1?share=1"))
        assertNull(mprisOpenLink("https://private.local/?url=$video"))
        assertNull(mprisOpenLink("https://example.com@youtube.com/watch?v=videoFile01"))
        assertNull(mprisOpenLink("https://youtube.com/redirect?q=$video"))
        assertNull(mprisOpenLink("https://youtube.com.evil.example/watch?v=videoFile01"))
        assertNull(mprisOpenLink("file:///home/user/test.wav"))
        assertNull(mprisOpenLink("prefix $video"))
    }

    @Suppress("UNCHECKED_CAST")
    private fun metadata(state: PlayerState) =
        state.mprisProperties(0.5f, false).getValue("Metadata").value as Map<String, Variant<*>>
}
