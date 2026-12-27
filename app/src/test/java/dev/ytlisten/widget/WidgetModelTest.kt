package dev.ytlisten.widget

import androidx.media3.common.Player
import dev.ytlisten.core.RepeatMode
import dev.ytlisten.data.PlaybackSnapshot
import dev.ytlisten.data.QueuedStream
import dev.ytlisten.data.TrackEntity
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class WidgetModelTest {

    // ---- layout choice (cell sizes from Android's widget sizing guidance: portrait 73n-16 x 118n-16) ----

    @Test fun commonGridSizesGetTheIntendedLayouts() {
        assertEquals(WidgetSize.COMPACT, WidgetSize.bestFit(130f, 102f)) // 2x1
        assertEquals(WidgetSize.COMPACT, WidgetSize.bestFit(174f, 102f)) // wider 2x1 grids still lack room for a title
        assertEquals(WidgetSize.MEDIUM, WidgetSize.bestFit(203f, 102f)) // 3x1
        assertEquals(WidgetSize.WIDE, WidgetSize.bestFit(276f, 102f)) // 4x1
        assertEquals(WidgetSize.WIDE, WidgetSize.bestFit(349f, 102f)) // 5x1
        assertEquals(WidgetSize.STACK, WidgetSize.bestFit(130f, 220f)) // 2x2
        assertEquals(WidgetSize.STACK, WidgetSize.bestFit(203f, 220f)) // 3x2
        assertEquals(WidgetSize.FULL, WidgetSize.bestFit(276f, 220f)) // 4x2
        assertEquals(WidgetSize.FULL, WidgetSize.bestFit(349f, 338f)) // 5x3
    }

    @Test fun shortLandscapeRowsStayOnOneRowLayouts() {
        assertEquals(WidgetSize.WIDE, WidgetSize.bestFit(553f, 51f))
        assertEquals(WidgetSize.WIDE, WidgetSize.bestFit(300f, 150f))
    }

    @Test fun tooSmallFallsBackToTheSmallestLayout() {
        assertEquals(WidgetSize.COMPACT, WidgetSize.bestFit(60f, 30f))
        assertEquals(WidgetSize.COMPACT, WidgetSize.bestFit(0f, 0f))
    }

    @Test fun everyLayoutIsChosenAtItsOwnSize() {
        for (size in WidgetSize.entries) assertEquals(size, WidgetSize.bestFit(size.minWidthDp, size.minHeightDp))
    }

    @Test fun rangesAreMonotonic() {
        // Growing a one-row widget never goes back to fewer controls.
        var last = WidgetSize.COMPACT.ordinal
        for (w in 110..600 step 5) {
            val size = WidgetSize.bestFit(w.toFloat(), 90f)
            assertTrue(size.minHeightDp < 100f)
            assertTrue("width $w went back to $size", size.ordinal >= last)
            last = size.ordinal
        }
    }

    // ---- play/pause ----

    @Test fun pauseIsOfferedWhilePlayingOrBuffering() {
        assertTrue(WidgetModel.showsPause(playWhenReady = true, playbackState = Player.STATE_READY))
        assertTrue(WidgetModel.showsPause(playWhenReady = true, playbackState = Player.STATE_BUFFERING))
    }

    @Test fun playIsOfferedWhenPausedEndedOrIdle() {
        assertFalse(WidgetModel.showsPause(playWhenReady = false, playbackState = Player.STATE_READY))
        assertFalse(WidgetModel.showsPause(playWhenReady = true, playbackState = Player.STATE_ENDED))
        assertFalse(WidgetModel.showsPause(playWhenReady = true, playbackState = Player.STATE_IDLE))
    }

    // ---- state identity ----

    @Test fun equalStatesAreEqualSoRepeatsAreDropped() {
        val a = WidgetState(WidgetTrack("abc", "Song", "Artist", "content://x/abc"), playing = true)
        val b = WidgetState(WidgetTrack("abc", "Song", "Artist", "content://x/abc"), playing = true)
        assertEquals(a, b)
        assertNotEquals(a, b.copy(playing = false))
    }

    @Test fun libraryRenamesShowOnTheCurrentAndNextTrack() {
        val queued = playing.copy(upNextId = "next")
        val shown = queued.withLibrary(
            WidgetLibraryMark("abc", "Renamed song", false),
            WidgetLibraryMark("next", "Renamed next song", null),
        )
        assertEquals("Renamed song", shown.track!!.title)
        assertEquals("Renamed next song", shown.upNext)
        assertEquals(false, shown.favorite)
    }

    @Test fun libraryRemovalClearsTheHeartAndKeepsTheQueueMetadata() {
        val queued = playing.copy(upNextId = "next")
        val shown = queued.withLibrary(WidgetLibraryMark("abc", null, null), WidgetLibraryMark("old", "Old next", true))
        assertEquals(queued.track, shown.track)
        assertEquals(queued.upNext, shown.upNext)
        assertNull(shown.favorite)
        assertEquals(queued, queued.withLibrary(WidgetLibraryMark("old", "Old title", false), null))
    }

    @Test fun serverCoverAddressesAreNeverPersisted() {
        val t = WidgetTrack("nd.123", "Song", "Artist", "https://example.org/cover?t=secret")
        assertNull(t.storedArtworkUri)
        assertEquals(t.copy(artworkUri = null).artKey, t.artKey)
        assertFalse(t.artKey.contains("secret"))
    }

    @Test fun artKeyFollowsTheTrackAndItsArtwork() {
        val t = WidgetTrack("abc", "Song", "Artist", "https://i.ytimg.com/vi/abc/hqdefault.jpg")
        assertEquals(t.artKey, t.copy(title = "Renamed").artKey)
        assertNotEquals(t.artKey, t.copy(artworkUri = "content://dev.ytlisten.artwork/abc").artKey)
        assertNotEquals(t.artKey, t.copy(mediaId = "abd").artKey)
        assertNotEquals(t.artKey, t.copy(artworkUri = null).artKey)
    }

    @Test fun aDownloadedCoverChangesThePausedTracksArtworkKey() = runBlocking {
        val signed = "https://music.example.org/rest/getCoverArt?t=secret"
        val row = entity("nd.song", "Song").copy(thumbnailUrl = signed)
        val downloaded = row.copy(localThumbPath = "/thumbs/nd.song.jpg")
        val cover = File("/thumbs/nd.song.sq.jpg")
        var lookups = 0
        val marks = flowOf(row, row.copy(progress = 0.5f), downloaded, downloaded.copy(lastPositionMs = 60_000L))
            .widgetLibraryMarks(row.id, includeArtwork = true) {
                lookups++
                cover
            }.toList()

        assertEquals(1, lookups)
        assertEquals(2, marks.size)
        val paused = WidgetState(WidgetTrack(row.id, row.title, row.channelName, signed), playing = false)
        val before = paused.withLibrary(marks.first(), null).track!!
        val after = paused.withLibrary(marks.last(), null).track!!
        assertNull(before.localArtwork)
        assertEquals(cover, after.localArtwork)
        assertNotEquals(before.artKey, after.artKey)
        assertFalse(after.artKey.contains("secret"))
        val stored = WidgetStore.storedForm(paused.withLibrary(marks.last(), null))
        assertNull(stored.track?.artworkUri)
        assertNull(stored.track?.localArtwork)
    }

    @Test fun anUpNextDownloadDoesNotChangeItsLibraryMark() = runBlocking {
        val row = entity("next", "Next song")
        val downloaded = row.copy(localThumbPath = "/thumbs/next.jpg")
        val marks = flowOf(row, downloaded, downloaded.copy(title = "Renamed next song"))
            .widgetLibraryMarks(row.id, includeArtwork = false) { error("Up next has no artwork") }.toList()

        assertEquals(listOf("Next song", "Renamed next song"), marks.map { it.title })
        assertTrue(marks.all { it.localArtwork == null })
    }

    @Test fun aMissingCachedCoverLeavesTheCurrentLibraryMarkUnchanged() = runBlocking {
        val row = entity("abc", "Song")
        val marks = flowOf(row, row.copy(localThumbPath = "/thumbs/missing.jpg"))
            .widgetLibraryMarks(row.id, includeArtwork = true) { null }.toList()

        assertEquals(listOf(WidgetLibraryMark(row.id, row.title, row.favorite)), marks)
    }

    // ---- artwork cropping ----

    @Test fun squareImagesAreUsedWhole() {
        assertArrayEquals(intArrayOf(0, 0, 300), WidgetModel.squareCrop(300, 300, letterboxed = false))
    }

    @Test fun wideImagesAreCroppedToTheirCentre() {
        assertArrayEquals(intArrayOf(140, 0, 360), WidgetModel.squareCrop(640, 360, letterboxed = false))
    }

    @Test fun letterboxedThumbnailsLoseTheirBars() {
        // 480x360 hqdefault: the picture is the 480x270 band in the middle.
        val (left, top, side) = WidgetModel.squareCrop(480, 360, letterboxed = true).toList()
        assertEquals(270, side)
        assertEquals(45, top)
        assertEquals(105, left)
        assertTrue(top + side <= 360 - 45)
    }

    @Test fun letterboxRecognisesYouTubeThumbnails() {
        assertTrue(WidgetModel.isLetterboxed("https://i.ytimg.com/vi/abc/hqdefault.jpg"))
        assertTrue(WidgetModel.isLetterboxed("https://i.ytimg.com/vi/abc/sddefault.jpg"))
        assertFalse(WidgetModel.isLetterboxed("https://i.ytimg.com/vi/abc/maxresdefault.jpg"))
        assertFalse(WidgetModel.isLetterboxed("content://dev.ytlisten.artwork/abc"))
    }

    // ---- tone ----

    @Test fun greysGiveNoTone() {
        assertNull(WidgetModel.tone(0xFF808080.toInt(), dark = true))
        assertNull(WidgetModel.tone(0xFF000000.toInt(), dark = false))
    }

    @Test fun toneKeepsTheHueAtThePaletteLightness() {
        val red = 0xFFE01010.toInt()
        val dark = WidgetModel.tone(red, dark = true)!!
        val light = WidgetModel.tone(red, dark = false)!!
        val darkHsl = WidgetModel.rgbToHsl(dark)
        val lightHsl = WidgetModel.rgbToHsl(light)
        assertEquals(0f, darkHsl[0], 2f)
        assertEquals(0.73f, darkHsl[2], 0.01f)
        assertEquals(0.36f, lightHsl[2], 0.01f)
        assertTrue(darkHsl[1] in 0.37f..0.76f)
        assertEquals(0xFF, dark ushr 24)
    }

    @Test fun hslRoundTrips() {
        for (rgb in listOf(0xFF39546E, 0xFFA9C1D9, 0xFF12171E, 0xFFFFFFFF, 0xFF00FF00, 0xFF7F00FF).map { it.toInt() }) {
            val (h, s, l) = WidgetModel.rgbToHsl(rgb).toList()
            val back = WidgetModel.hslToRgb(h, s, l)
            for (shift in listOf(16, 8, 0)) {
                assertClose("channel $shift of ${Integer.toHexString(rgb)}", rgb shr shift and 255, back shr shift and 255, 1)
            }
        }
    }

    // ---- position ----

    private fun progress(position: Long = 60_000, duration: Long = 200_000, at: Long = 1_000, advancing: Boolean = true, speed: Float = 1f) =
        WidgetProgress(position, duration, sampledAt = at, advancing = advancing, speed = speed)

    @Test fun aPlayingPositionMovesOnWithTime() {
        val p = progress()
        assertEquals(60_000, p.positionAt(1_000))
        assertEquals(70_000, p.positionAt(11_000))
        assertEquals(300, p.permille(1_000))
        assertEquals(350, p.permille(11_000))
    }

    @Test fun aPausedPositionStaysPut() {
        val p = progress(advancing = false)
        assertEquals(60_000, p.positionAt(500_000))
        assertFalse(p.countsAlone)
    }

    @Test fun pausedSamplesOnlyChangeOnASeekOrDurationChange() {
        val paused = WidgetModel.sampleProgress(60_000, 200_000, 1_000, advancing = false, speed = 1f)
        assertEquals(paused, WidgetModel.sampleProgress(60_000, 200_000, 2_000, advancing = false, speed = 2f))
        val seek = WidgetModel.sampleProgress(90_000, 200_000, 3_000, advancing = false, speed = 1f)
        assertNotEquals(paused, seek)
        assertEquals(90_000L, seek.positionAt(5_000))
        assertNotEquals(seek, WidgetModel.sampleProgress(90_000, 210_000, 3_000, advancing = false, speed = 1f))
    }

    @Test fun thePositionFollowsThePlaybackSpeed() {
        assertEquals(80_000, progress(speed = 2f).positionAt(11_000))
        assertEquals(65_000, progress(speed = 0.5f).positionAt(11_000))
    }

    @Test fun thePositionStaysInsideTheTrack() {
        assertEquals(200_000, progress().positionAt(10_000_000))
        assertEquals(1000, progress().permille(10_000_000))
        // A clock read a moment before the sample never moves it backwards.
        assertEquals(60_000, progress().positionAt(0))
        assertEquals(0, progress(duration = 0).permille(5_000))
    }

    @Test fun onlyNormalSpeedPlaybackCanCountByItself() {
        assertTrue(progress().countsAlone)
        assertFalse(progress(speed = 1.5f).countsAlone)
        assertFalse(progress(advancing = false).countsAlone)
    }

    @Test fun theClockBaseShowsThePositionAtTheSample() {
        val p = progress(position = 60_000, at = 100_000)
        // A Chronometer shows now - base: at the sample, that's the position; a second later, a second more.
        assertEquals(60_000, 100_000 - p.clockBase)
        assertEquals(61_000, 101_000 - p.clockBase)
    }

    // ---- position redraws ----

    @Test fun aTypicalSongRedrawsEveryFewSeconds() {
        assertEquals(3_500L, WidgetModel.tickIntervalMs(progress(duration = 210_000)))
    }

    @Test fun redrawsAreNeverTooFrequentNorTooRare() {
        assertEquals(WidgetModel.MIN_TICK_MS, WidgetModel.tickIntervalMs(progress(duration = 30_000)))
        assertEquals(WidgetModel.MAX_TICK_MS, WidgetModel.tickIntervalMs(progress(duration = 4 * 3_600_000L)))
    }

    @Test fun fasterPlaybackRedrawsSooner() {
        assertEquals(3_000L, WidgetModel.tickIntervalMs(progress(duration = 360_000, speed = 2f)))
    }

    @Test fun nothingRedrawsWhilePausedOrWithoutADuration() {
        assertNull(WidgetModel.tickIntervalMs(null))
        assertNull(WidgetModel.tickIntervalMs(progress(advancing = false)))
        assertNull(WidgetModel.tickIntervalMs(progress(duration = 0)))
        assertNull(WidgetModel.tickIntervalMs(progress(speed = 0f)))
    }

    // ---- saving ----

    private val playing = WidgetState(
        track = WidgetTrack("abc", "Song", "Artist", null),
        playing = true,
        sounding = true,
        progress = progress(),
        upNext = "Next song",
        shuffle = true,
        favorite = true,
    )

    @Test fun aStoppedStateNeverPlays() {
        val s = playing.stopped()
        assertFalse(s.playing)
        assertFalse(s.sounding)
        assertFalse(s.progress!!.advancing)
        assertEquals(playing.progress!!.positionMs, s.progress!!.positionMs)
        assertEquals(playing.copy(playing = false, sounding = false, progress = s.progress), s)
    }

    @Test fun positionTicksWhilePlayingAreNotRewritten() {
        val a = WidgetStore.storedForm(playing)
        val b = WidgetStore.storedForm(playing.copy(progress = progress(position = 90_000, at = 31_000)))
        assertEquals(a, b)
        // The old position may belong to another track: it's forgotten, not kept.
        assertEquals(-1L, a.progress!!.positionMs)
        assertEquals(200_000L, a.progress!!.durationMs)
    }

    @Test fun aPausedPositionIsKept() {
        val paused = playing.copy(playing = false, sounding = false, progress = progress(advancing = false))
        assertEquals(60_000L, WidgetStore.storedForm(paused).progress!!.positionMs)
        assertNotEquals(WidgetStore.storedForm(paused), WidgetStore.storedForm(paused.copy(progress = progress(position = 61_000, advancing = false))))
    }

    @Test fun whatTheWidgetShowsIsSaved() {
        val stored = WidgetStore.storedForm(playing)
        assertEquals(playing.track, stored.track)
        assertEquals("Next song", stored.upNext)
        assertTrue(stored.shuffle)
        assertEquals(true, stored.favorite)
        assertNotEquals(stored, WidgetStore.storedForm(playing.copy(favorite = false)))
        assertNotEquals(stored, WidgetStore.storedForm(playing.copy(favorite = null)))
    }

    @Test fun aClearedRestoredQueueOverridesTheCachedTrack() = runBlocking {
        val snapshot = PlaybackSnapshot(emptyList(), 0, 0, false, RepeatMode.OFF, 1f)
        val restored = playing.restoreFromQueue(snapshot, { error("No current track") }, { error("No queue to load") })
        assertEquals(WidgetState.EMPTY, restored)
    }

    @Test fun restoringAServerTrackDiscardsSignedArtworkFromBothCaches() = runBlocking {
        for (id in listOf("nd.song", "nd.${"a".repeat(32)}~song")) {
            val signed = "https://music.example.org/rest/getCoverArt?t=secret"
            val current = entity(id, "Server song").copy(thumbnailUrl = signed)
            val snapshot = PlaybackSnapshot(listOf(id), 0, 0, false, RepeatMode.OFF, 1f)
            val cached = WidgetState(WidgetTrack(id, "Cached", "Artist", signed), playing = false)
            for (state in listOf(WidgetState.EMPTY, cached)) {
                val restored = state.restoreFromQueue(snapshot, { current }) { error("Only one track") }
                assertEquals("Server song", restored.track?.title)
                assertNull(restored.track?.artworkUri)
            }
        }
    }

    @Test fun aRestoredQueueTakesItsPositionAndNextTrackFromPlayback() = runBlocking {
        val cached = WidgetStore.storedForm(playing.stopped())
        val current = entity("abc", "Renamed song")
        val next = entity("next", "New next")
        val snapshot = PlaybackSnapshot(listOf(current.id, next.id), 0, 90_000, false, RepeatMode.OFF, 1f)
        val tracks = listOf(current, next).associateBy { it.id }
        val restored = cached.restoreFromQueue(snapshot, tracks::get) { error("Only the shown tracks are needed") }
        assertEquals(90_000L, restored.progress!!.positionMs)
        assertEquals(200_000L, restored.progress!!.durationMs)
        assertEquals("Renamed song", restored.track!!.title)
        assertEquals("New next", restored.upNext)
        assertEquals("next", restored.upNextId)
        assertEquals(false, restored.favorite)
        assertFalse(restored.shuffle)
        assertFalse(restored.playing)
    }

    @Test fun aRestoredStreamShowsItsNameAndTheNextTrackWithoutFakeLibraryActions() = runBlocking {
        val next = entity("next", "Saved next")
        val id = "fixture0001"
        val snapshot = PlaybackSnapshot(
            listOf(id, next.id), 0, 7_123, false, RepeatMode.OFF, 1f,
            streams = mapOf(id to QueuedStream("Transient", "Performer", 60)),
        )
        val restored = playing.restoreFromQueue(snapshot, { if (it == next.id) next else null }) {
            error("The next title should be available without rebuilding the entire queue")
        }
        assertEquals("Transient", restored.track?.title)
        assertEquals(7_123L, restored.progress?.positionMs)
        assertEquals("Saved next", restored.upNext)
        assertNull(restored.favorite)
    }

    @Test fun aRemovedCurrentTrackRestoresTheNextSurvivorFromTheBeginning() = runBlocking {
        val previous = entity("prev", "Previous song")
        val next = entity("next", "New song").copy(durationSec = 180L)
        val snapshot = PlaybackSnapshot(listOf(previous.id, "abc", next.id), 1, 10_000, true, RepeatMode.ALL, 1f)
        val restored = playing.restoreFromQueue(snapshot, { null }, { listOf(previous, next) })
        assertEquals(next.id, restored.track!!.mediaId)
        assertEquals(0L, restored.progress!!.positionMs)
        assertEquals(180_000L, restored.progress!!.durationMs)
        assertEquals(previous.id, restored.upNextId)
        assertEquals(false, restored.favorite)
    }

    private fun entity(id: String, title: String) = TrackEntity(
        id = id,
        title = title,
        channelName = "Artist",
        channelId = null,
        durationSec = -1,
        thumbnailUrl = null,
        localThumbPath = null,
        addedAt = 0,
        downloadState = "STREAMING",
        progress = 0f,
        localPath = null,
        fileSizeBytes = 0,
        errorMessage = null,
        lastPlayedAt = null,
        playCount = 0,
        lastPositionMs = 0,
        favorite = false,
        sourceUsed = null,
        mimeType = null,
    )

    private fun assertClose(message: String, expected: Int, actual: Int, delta: Int) =
        assertTrue("$message: expected $expected, got $actual", kotlin.math.abs(expected - actual) <= delta)
}
