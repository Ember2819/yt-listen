package dev.ytlisten.ui.common

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AudioShareTest {
    private val root = Files.createTempDirectory("listen-share").toFile()
    private val shared = File(root, "shared")
    private val audio = File(root, "track.mp3")

    @After fun cleanUp() {
        root.deleteRecursively()
    }

    @Test fun sharingAnotherFileDoesNotChangeAnOutstandingShare() {
        audio.writeBytes(byteArrayOf(1, 2, 3))
        val first = checkNotNull(copyForSharing(audio, shared))
        audio.writeBytes(byteArrayOf(4, 5, 6))
        val second = checkNotNull(copyForSharing(audio, shared))
        assertNotEquals(first, second)
        assertArrayEquals(byteArrayOf(1, 2, 3), first.readBytes())
        assertArrayEquals(byteArrayOf(4, 5, 6), second.readBytes())
    }

    @Test fun staleCopiesAreCleanedUpOnTheNextShare() {
        audio.writeBytes(byteArrayOf(1))
        val first = checkNotNull(copyForSharing(audio, shared))
        check(first.setLastModified(1))
        copyForSharing(audio, shared)
        assertFalse(first.exists())
        assertArrayEquals(byteArrayOf(1), audio.readBytes())
    }

    @Test fun aRemovedDownloadDoesNotOpenANewShare() {
        assertNull(copyForSharing(audio, shared))
        assertFalse(shared.exists())
    }

    @Test fun anEmptyDownloadNeverReachesTheShareChooser() {
        audio.writeBytes(byteArrayOf())
        assertNull(copyForSharing(audio, shared))
        assertFalse(shared.exists())
    }

    @Test fun aTruncatedDownloadIsRejectedBeforeCopying() {
        audio.writeBytes(byteArrayOf(1, 2))
        assertNull(copyForSharing(audio, shared, recordedBytes = 3L))
        assertFalse(shared.exists())
        assertArrayEquals(audio.readBytes(), checkNotNull(copyForSharing(audio, shared, recordedBytes = 2L)).readBytes())
    }
}
