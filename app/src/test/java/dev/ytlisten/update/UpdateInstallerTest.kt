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

    @Test fun confirmationWaitsForAResumedActivityAndCanOnlyBeOpenedOnce() {
        val active = SessionRecord().restore()
        active.commit(17, Job()) {}
        active.defer(17, "install")
        val first = requireNotNull(active.confirmations.value)
        active.defer(18, "unrelated session")
        assertEquals("install", active.take(first))
        assertNull(active.take(first))
        assertNull(active.confirmations.value)
        assertEquals(InstallOutcome.Success, active.receive(17) { InstallOutcome.Success })
    }

    @Test fun dismissalOrTerminalResultWithdrawsAnyPendingConfirmation() {
        val active = SessionRecord().restore()
        active.commit(17, Job()) {}
        active.defer(17, "dismissed")
        val dismissed = requireNotNull(active.confirmations.value)
        active.clear()
        assertNull(active.confirmations.value)
        active.commit(18, Job()) {}
        active.defer(18, "aborted")
        val aborted = requireNotNull(active.confirmations.value)
        assertNull(active.take(dismissed))
        assertEquals(InstallOutcome.Aborted, active.receive(18) { InstallOutcome.Aborted })
        assertNull(active.take(aborted))
        assertNull(active.confirmations.value)
    }

    @Test fun aStaleCollectorCannotStealANewerRequest() {
        val active = SessionRecord().restore()
        active.commit(17, Job()) {}
        active.defer(17, "old")
        val old = requireNotNull(active.confirmations.value)
        active.defer(17, "new")
        assertNull(active.take(old))
        assertEquals("new", active.take(requireNotNull(active.confirmations.value)))
    }

    @Test fun aDeferredConfirmationSurvivesProcessLossUntilConsumed() {
        val record = SessionRecord()
        val first = record.restore()
        first.commit(32, Job()) {}
        first.defer(32, "install")
        first.defer(33, "stale")
        val recreated = record.restore()
        val confirmation = requireNotNull(recreated.confirmations.value)
        assertEquals("install", recreated.take(confirmation))
        assertNull(record.restore().confirmations.value)
        assertEquals(InstallOutcome.Success, record.restore().receive(32) { InstallOutcome.Success })
        assertNull(record.sessionId)
    }

    @Test fun restoreCannotResurrectDismissalsOrReplaceFreshCallbacks() {
        val record = SessionRecord()
        val first = record.restore()
        first.commit(42, Job()) {}
        first.defer(42, "pending")
        first.clear()
        assertNull(record.restore().confirmations.value)
        val second = record.restore()
        second.commit(43, Job()) {}
        second.defer(43, "new")
        second.restore { error("Already have a newer confirmation") }
        assertEquals("new", second.confirmations.value?.request)
        second.receive(43) { InstallOutcome.Aborted }
        assertNull(record.restore().confirmations.value)
    }

    private class SessionRecord {
        var sessionId: Int? = null
        var request: String? = null

        fun restore() = ActiveInstallSession<String>(
            read = { sessionId },
            save = {
                sessionId = it
                request = null
                true
            },
            saveRequest = { id, value ->
                assertEquals(sessionId, id)
                request = value
            },
        ).apply { restore { request } }
    }
}
