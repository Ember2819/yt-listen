package dev.ytlisten.download

import dev.ytlisten.extract.ServerSessions
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ServerDownloadSessionTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun signOutWaitsForTheRenameAndTransactionCommit() = runTest {
        val sessions = ServerSessions()
        val session = ServerDownloadSession(sessions)
        val part = files.newFile("song.part").apply { writeText("audio") }
        val dest = File(files.root, "song.mp3")
        val checked = CompletableDeferred<Unit>()
        val allowRename = CompletableDeferred<Unit>()
        val renamed = CompletableDeferred<Unit>()
        val allowCommit = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()

        val finish = launch {
            session.commitIfCurrent {
                checked.complete(Unit)
                allowRename.await()
                assertTrue(part.renameTo(dest))
                events += "renamed"
                renamed.complete(Unit)
                // Model Room returning only after it commits the transaction.
                allowCommit.await()
                events += "DONE"
            }
        }
        checked.await()
        val signOut = launch(start = CoroutineStart.UNDISPATCHED) {
            sessions.change { events += "signed out" }
        }
        allowRename.complete(Unit)
        renamed.await()
        allowCommit.complete(Unit)

        finish.join()
        signOut.join()
        assertEquals(listOf("renamed", "DONE", "signed out"), events)
        assertEquals("audio", dest.readText())
    }

    @Test fun aSignOutThatStartsFirstRejectsTheOldCommitWithoutTouchingFiles() = runTest {
        val sessions = ServerSessions()
        val session = ServerDownloadSession(sessions)
        val part = files.newFile("song.part").apply { writeText("new audio") }
        val dest = files.newFile("song.mp3").apply { writeText("existing audio") }
        val signedOut = CompletableDeferred<Unit>()
        val signOut = launch(start = CoroutineStart.UNDISPATCHED) {
            sessions.change { signedOut.await() }
        }
        val finish = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { session.commitIfCurrent { part.renameTo(dest) } }
        }
        val waitedForSignOut = !finish.isCompleted
        signedOut.complete(Unit)
        signOut.join()

        val failure = finish.await().exceptionOrNull()
        assertTrue(waitedForSignOut)
        assertTrue(failure is IllegalStateException)
        assertEquals("Server account changed. Reconnect and retry.", failure?.message)
        assertEquals("existing audio", dest.readText())
        assertEquals("new audio", part.readText())
    }
}
