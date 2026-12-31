package dev.ytlisten.ui.settings

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class FileBackupDocumentTest {
    @get:Rule val folder = TemporaryFolder()

    private fun names() = folder.root.list()!!.sorted()

    @Test fun replacesAnExistingBackupOnlyWhenTheExportCloses() {
        val file = folder.newFile("library.listen").apply { writeText("old") }
        val document = FileBackupDocument(file)
        document.openOutput().use {
            it.write("new".toByteArray())
            assertEquals("old", file.readText())
        }
        assertEquals("new", file.readText())
        assertEquals("library.listen", document.displayName())
        assertArrayEquals("new".toByteArray(), document.openInput().use { it.readBytes() })
        assertEquals(listOf("library.listen"), names())
    }

    @Test fun discardKeepsTheFileTheListenerChoseToReplace() {
        val file = folder.newFile("library.listen").apply { writeText("old") }
        FileBackupDocument(file).discard()
        assertEquals("old", file.readText())
    }

    @Test fun aTargetThatCannotBeReplacedLeavesNoPartialFile() {
        val target = folder.newFolder("library.listen")
        File(target, "keep").writeText("old")
        assertThrows(IOException::class.java) {
            FileBackupDocument(target).openOutput().use { it.write(1) }
        }
        assertEquals("old", File(target, "keep").readText())
        assertEquals(listOf("library.listen"), names())
    }

    @Test fun aMissingFolderFailsBeforeAnythingIsWritten() {
        assertThrows(IOException::class.java) { FileBackupDocument(File(folder.root, "gone/library.listen")).openOutput() }
        assertTrue(names().isEmpty())
    }

    @Test fun addsTheExtensionUnlessThatWouldReplaceAnUnconfirmedFile() {
        val plain = File(folder.root, "library")
        assertEquals(File(folder.root, "library.listen"), backupTarget(plain))
        assertEquals(File(folder.root, "library.bak"), backupTarget(File(folder.root, "library.bak")))
        folder.newFile("library.listen")
        assertEquals(plain, backupTarget(plain))
    }
}
