package dev.ytlisten.ui.settings

import dev.ytlisten.core.LibraryRepository
import dev.ytlisten.data.LibraryBackupException
import dev.ytlisten.ui.preview.FakeContainer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream

class LibraryTransferTest {
    private val library = FakeContainer.create(empty = true).library
    private val bytes = byteArrayOf(1, 2, 3)

    private fun exporting(write: suspend (OutputStream) -> Unit) = object : LibraryRepository by library {
        override suspend fun exportLibrary(output: OutputStream) = write(output)
    }

    @Test fun encodingFailureDiscardsThePickerDocumentWithoutOpeningIt() = runTest {
        val failure = LibraryBackupException.tooLargeToExport()
        val transfer = LibraryTransfer(exporting { throw failure }, this)
        var discarded = false
        transfer.export(
            displayName = { "backup.listen" },
            openOutput = { error("Opening the document before encoding completed") },
            discard = { discarded = true },
        )

        assertEquals(BackupState.Failed(checkNotNull(failure.message)), transfer.state.first { it != BackupState.Exporting })
        assertTrue(discarded)
    }

    @Test fun missingOutputStreamDiscardsThePickerDocument() = runTest {
        val transfer = LibraryTransfer(exporting { it.write(bytes) }, this)
        var discarded = false
        transfer.export({ "backup.listen" }, { null }, { discarded = true })

        assertTrue(transfer.state.first { it != BackupState.Exporting } is BackupState.Failed)
        assertTrue(discarded)
    }

    @Test fun cancellationDiscardsThePickerDocumentAndReturnsToIdle() = runTest {
        val exportJob = Job(coroutineContext[Job])
        val exportScope = CoroutineScope(coroutineContext + exportJob)
        val encoding = CompletableDeferred<Unit>()
        val transfer = LibraryTransfer(exporting {
            encoding.complete(Unit)
            awaitCancellation()
        }, exportScope)
        var discarded = false
        transfer.export({ "backup.listen" }, { error("Opening a cancelled export") }, { discarded = true })

        encoding.await()
        exportJob.cancelAndJoin()

        assertEquals(BackupState.Idle, transfer.state.value)
        assertTrue(discarded)
    }

    @Test fun closeFailureDiscardsThePickerDocument() = runTest {
        val transfer = LibraryTransfer(exporting { it.write(bytes) }, this)
        val output = object : ByteArrayOutputStream() {
            override fun close() = throw IOException("Could not finish writing")
        }
        var discarded = false
        transfer.export({ "backup.listen" }, { output }, { discarded = true })

        assertTrue(transfer.state.first { it != BackupState.Exporting } is BackupState.Failed)
        assertTrue(discarded)
    }

    @Test fun completedExportKeepsTheDocument() = runTest {
        val transfer = LibraryTransfer(exporting { it.write(bytes) }, this)
        val output = ByteArrayOutputStream()
        var discarded = false
        transfer.export({ "backup.listen" }, { output }, { discarded = true })

        assertEquals(BackupState.Exported("backup.listen"), transfer.state.first { it != BackupState.Exporting })
        assertArrayEquals(bytes, output.toByteArray())
        assertFalse(discarded)
    }
}
