package dev.ytlisten.data

import dev.ytlisten.core.NavidromeId
import dev.ytlisten.core.SoundCloudId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StorageArtworkTest {
    @get:Rule val files = TemporaryFolder()

    private val origin = "0".repeat(32)
    private val pairedIds = listOf("sc.artist.song", "nd.song", "nd.$origin~song")
    private val storage by lazy { Storage(files.root).also { it.thumbDir.mkdirs() } }

    @Test fun pairedTracksKeepBothCoversWhenTheOtherTrackIsDeleted() {
        for (id in pairedIds) {
            val otherId = "${id}_sq"
            val wide = storage.thumbFile(id)
            val square = storage.squareThumbFile(id)
            val otherWide = storage.thumbFile(otherId)
            val otherSquare = storage.squareThumbFile(otherId)
            assertEquals(4, setOf(wide, square, otherWide, otherSquare).size)

            otherWide.writeText("other wide")
            otherSquare.writeText("other square")
            wide.writeText("wide")
            square.writeText("square")
            assertEquals("square", storage.cachedArtworkFile(id)?.readText())
            assertEquals("other square", storage.cachedArtworkFile(otherId)?.readText())

            storage.deleteAll(id)
            assertFalse(wide.exists())
            assertFalse(square.exists())
            assertEquals("other wide", otherWide.readText())
            assertEquals("other square", otherSquare.readText())

            wide.writeText("wide")
            square.writeText("square")
            storage.deleteAll(otherId)
            assertFalse(otherWide.exists())
            assertFalse(otherSquare.exists())
            assertEquals("wide", wide.readText())
            assertEquals("square", square.readText())
        }
    }

    @Test fun olderDownloadsUseTheirWideArtOfflineWithoutTouchingTheAmbiguousFile() {
        for (id in pairedIds) {
            val ambiguous = File(storage.thumbDir, "${id}_sq.jpg").apply { writeText("unknown owner") }
            val wide = File(storage.thumbDir, "$id.jpg").apply { writeText("old wide") }

            assertEquals(wide, storage.cachedArtworkFile(id))
            assertFalse(storage.squareThumbFile(id).exists())
            assertTrue(wide.delete())
            assertNull(storage.cachedArtworkFile(id))

            storage.deleteAll(id)
            assertEquals("unknown owner", ambiguous.readText())
        }
    }

    @Test fun unambiguousLegacySquareFilesStillWorkOffline() {
        val longServerId = requireNotNull(NavidromeId.of("a".repeat(120), origin))
        for (id in listOf("abcdefghijk", longServerId)) {
            val legacy = File(storage.thumbDir, "${id}_sq.jpg").apply { writeText("old square") }
            assertEquals(legacy, storage.cachedArtworkFile(id))

            storage.deleteAll(id)
            assertFalse(legacy.exists())
        }
    }

    @Test fun aLegacySquareAloneIsNotTheCoverOfASimilarlyNamedSong() {
        for (id in pairedIds) {
            val otherId = "${id}_sq"
            val originalSquare = File(storage.thumbDir, "$otherId.jpg").apply { writeText("old square") }
            assertNull(storage.cachedArtworkFile(otherId))

            originalSquare.writeText("other wide")
            File(storage.thumbDir, "${otherId}_sq.jpg").writeText("other square")
            assertEquals("other wide", storage.cachedArtworkFile(otherId)?.readText())
        }
    }

    @Test fun longestSoundCloudTrackCanStillStoreItsSquareCover() {
        val id = requireNotNull(SoundCloudId.of("artist", "a".repeat(190)))
        val square = storage.squareThumbFile(id).apply { writeText("square") }

        assertEquals(storage.thumbFile(id).name.length + 3, square.name.length)
        assertEquals(square, storage.cachedArtworkFile(id))
    }
}
