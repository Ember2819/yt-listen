package dev.ytlisten.update

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream

class UpdateInstallerTest {
    @Test fun copiesTheEntireApkWhileActive() {
        val apk = ByteArray(130_000) { it.toByte() }
        val output = ByteArrayOutputStream()

        copyApk(apk.inputStream(), output, Job())

        assertArrayEquals(apk, output.toByteArray())
    }

    @Test fun copyStopsAfterTheCurrentChunkWhenDismissed() {
        val owner = Job()
        val output = object : ByteArrayOutputStream() {
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                super.write(bytes, offset, length)
                owner.cancel()
            }
        }

        assertThrows(CancellationException::class.java) {
            copyApk(ByteArray(130_000).inputStream(), output, owner)
        }
        assertEquals(64 * 1024, output.size())
    }

    @Test fun dismissalAfterCopyPreventsCommit() {
        val owner = Job()
        val record = SessionRecord()
        owner.cancel()

        assertThrows(CancellationException::class.java) {
            record.restore().commit(17, owner) { error("Dismissed install committed") }
        }
        assertNull(record.sessionId)
    }

    @Test fun dismissedSessionCannotLaunchConfirmationOrReportAResultForItsReplacement() {
        val record = SessionRecord()
        val active = record.restore()
        active.commit(17, Job()) {}
        assertEquals(17, active.clear())
        assertNull(record.restore().receive(17) { error("Dismissed install opened confirmation") })

        active.commit(18, Job()) {}
        assertNull(active.receive(17) { error("Dismissed install delivered a result") })
        assertEquals(18, record.sessionId)
    }

    @Test fun recreatedProcessAcceptsConfirmationAndConsumesTheFinalResultOnce() {
        val record = SessionRecord()
        record.restore().commit(17, Job()) { assertEquals(17, record.sessionId) }

        var shown = 0
        assertNull(record.restore().receive(17) {
            shown++
            null
        })
        assertEquals(1, shown)
        assertEquals(InstallOutcome.Success, record.restore().receive(17) { InstallOutcome.Success })
        assertNull(record.restore().receive(17) { error("Terminal result was delivered twice") })
        assertNull(record.sessionId)
    }

    @Test fun failedCommitClearsTheSavedSession() {
        val record = SessionRecord()

        assertThrows(IllegalStateException::class.java) {
            record.restore().commit(17, Job()) { error("Commit failed") }
        }
        assertNull(record.sessionId)
    }

    private class SessionRecord {
        var sessionId: Int? = null

        fun restore() = ActiveInstallSession(read = { sessionId }, save = {
            sessionId = it
            true
        })
    }
}
