package dev.ytlisten.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StorageAudioTest {
    @get:Rule val files = TemporaryFolder()

    private val id = "sc.artist.track"
    private val other = "${id}_sq"
    private val storage by lazy { Storage(files.root) }

    private fun samples(): Set<File> {
        val audio = listOf("part", "part.json", "ytdlp.m4a.part", "ytdlp.webm", "mp3", "m4a")
        return (audio.map { storage.audioFile(id, it) } + listOf(
            storage.audioFile(other, "m4a"), storage.partFile(other),
            storage.chaptersFile(id), storage.thumbFile(id), storage.squareThumbFile(id),
        )).onEach {
            it.parentFile!!.mkdirs()
            it.writeText(it.name)
        }.toSet()
    }

    @Test fun finishingKeepsThePublishedFileChaptersAndCovers() {
        val before = samples()
        val published = storage.audioFile(id, "m4a")
        storage.removeAudioFiles(id, keep = published)
        for (file in before) {
            val kept = file == published || file.parentFile != storage.audioDir || file.name.startsWith("$other.")
            assertEquals(file.name, kept, file.exists())
            if (kept) assertEquals(file.name, file.readText())
        }
    }

    @Test fun clearingOnlyTheAudioLeavesArtworkAndOtherDownloads() {
        samples()
        storage.deleteAudio(id)
        assertEquals(setOf(storage.audioFile(other, "m4a"), storage.partFile(other)), storage.audioDir.listFiles()!!.toSet())
        assertFalse(storage.chaptersFile(id).exists())
        assertTrue(storage.thumbFile(id).isFile)
        assertTrue(storage.squareThumbFile(id).isFile)
        storage.deleteAll(id)
        assertFalse(storage.thumbFile(id).exists())
        assertFalse(storage.squareThumbFile(id).exists())
        assertTrue(storage.partFile(other).isFile)
    }

    @Test fun cancellingOnlyRemovesTheSelectedPartialFiles() {
        val before = samples()
        val partials = setOf(
            storage.partFile(id), storage.partMetaFile(id),
            storage.audioFile(id, "ytdlp.webm"), storage.audioFile(id, "ytdlp.m4a.part"),
        )
        storage.deletePartial(id)
        assertEquals(before - partials, before.filterTo(mutableSetOf()) { it.isFile })
    }
}
