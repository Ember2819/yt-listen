package dev.ytlisten.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class ListeningStatsRecordingTest {
    @Test fun pauseAfterResetKeepsOnlyPostResetTimeEvenIfWallClockChanges() = runTest {
        val recording = ListeningStatsRecording { 5_000L }
        val beforeReset = Instant.parse("2026-12-26T00:00:00Z")

        recording.clear {}
        for (instant in listOf(beforeReset.minusSeconds(3_600), beforeReset.plusSeconds(3_600))) {
            val wallEnd = instant.atZone(ZoneOffset.UTC)
            val days = mutableMapOf<Long, Long>()
            recording.recordListening(start = 1_000L, end = 5_020L) { ms ->
                days.putAll(listeningByDay(wallEnd, ms))
            }
            assertEquals(mapOf(wallEnd.toLocalDate().toEpochDay() to 20L), days)
        }
    }

    @Test fun resetWhileStoppedRejectsDelayedFlushAndPlay() = runTest {
        val recording = ListeningStatsRecording { 5_000L }
        val rows = mutableListOf("stored")
        val oldPlay = recording.capturePlay()

        recording.clear { rows.clear() }
        recording.recordListening(start = 1_000L, end = 5_000L) { rows += "delayed pause" }
        recording.recordPlay(oldPlay) { rows += "delayed play" }
        assertTrue(rows.isEmpty())

        val newPlay = recording.capturePlay()
        recording.recordPlay(newPlay) { rows += "new play" }
        recording.recordListening(start = 5_000L, end = 5_500L) { rows += "$it ms" }
        assertEquals(listOf("new play", "500 ms"), rows)
    }

    @Test fun resetWaitsForAllPartsOfAnInFlightWrite() = runTest {
        val recording = ListeningStatsRecording { 5_000L }
        val resumeWrite = CompletableDeferred<Unit>()
        val rows = mutableListOf<String>()
        val oldWrite = launch(start = CoroutineStart.UNDISPATCHED) {
            recording.recordListening(start = 1_000L, end = 4_000L) {
                rows += "first day"
                resumeWrite.await()
                rows += "second day"
            }
        }
        val reset = launch(start = CoroutineStart.UNDISPATCHED) { recording.clear { rows.clear() } }

        val rowsWhileWriting = rows.toList()
        resumeWrite.complete(Unit)
        oldWrite.join()
        reset.join()
        assertEquals(listOf("first day"), rowsWhileWriting)
        assertTrue(rows.isEmpty())
    }

    @Test fun writesDuringDeletionUseItsCutoffEvenIfTheCallerIsCancelled() = runTest {
        val recording = ListeningStatsRecording { 5_000L }
        val resumeDelete = CompletableDeferred<Unit>()
        val rows = mutableListOf("stored")
        val oldPlay = recording.capturePlay()
        val reset = launch(start = CoroutineStart.UNDISPATCHED) {
            recording.clear {
                resumeDelete.await()
                rows.clear()
            }
        }
        val newPlay = recording.capturePlay()
        val writes = launch(start = CoroutineStart.UNDISPATCHED) {
            recording.recordPlay(oldPlay) { rows += "old play" }
            recording.recordPlay(newPlay) { rows += "new play" }
            recording.recordListening(start = 1_000L, end = 5_020L) { rows += "$it ms" }
        }

        val rowsWhileDeleting = rows.toList()
        reset.cancel()
        resumeDelete.complete(Unit)
        reset.join()
        writes.join()
        assertEquals(listOf("stored"), rowsWhileDeleting)
        assertEquals(listOf("new play", "20 ms"), rows)
    }

    @Test fun consecutiveResetsUseTheLatestCutoff() = runTest {
        var now = 5_000L
        val recording = ListeningStatsRecording { now }
        val rows = mutableListOf<String>()
        recording.clear { rows.clear() }
        val betweenResets = recording.capturePlay()
        now = 5_100L
        recording.clear { rows.clear() }

        recording.recordPlay(betweenResets) { rows += "between resets" }
        recording.recordListening(start = 4_000L, end = 5_050L) { rows += "delayed flush" }
        recording.recordListening(start = 5_050L, end = 5_111L) { rows += "$it ms" }
        assertEquals(listOf("11 ms"), rows)
    }
}
