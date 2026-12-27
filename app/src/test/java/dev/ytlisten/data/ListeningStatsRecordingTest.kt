package dev.ytlisten.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class ListeningStatsRecordingTest {
    private val newYork = ZoneId.of("America/New_York")

    @Test fun zoneChangeDuringPlaybackKeepsAccruedTimeOnItsOriginalDay() = runTest {
        val recording = ListeningStatsRecording { 0L }
        val start = sample(1_000L, "2026-12-27T04:59:54Z")
        val session = ListeningSession("id", "title", "channel", start)

        val beforeChange = requireNotNull(session.flush(sample(8_000L, "2026-12-27T05:00:01Z", newYork)))
        val beforePause = requireNotNull(session.flush(sample(9_000L, "2026-12-27T05:00:02Z", newYork)))
        val day = LocalDate.of(2026, 12, 27).toEpochDay()
        val writes = mutableListOf<Map<Long, Long>>()
        recording.recordListening(beforeChange) { writes += it }
        recording.recordListening(beforePause) { writes += it }

        assertEquals(listOf(mapOf(day to 7_000L), mapOf(day to 1_000L)), writes)
        assertEquals(beforeChange.endElapsed, beforePause.startElapsed)
    }

    @Test fun pauseAfterResetKeepsOnlyPostResetTimeEvenIfWallClockChanges() = runTest {
        val recording = ListeningStatsRecording { 5_000L }
        recording.clear {}
        val start = sample(1_000L, "2026-12-27T23:59:54Z")
        val day = start.wall.toLocalDate().toEpochDay()
        for (changedWall in listOf("2026-12-26T12:00:00Z", "2026-12-29T12:00:00Z")) {
            val session = ListeningSession("id", "title", "channel", start)
            val changed = sample(8_000L, changedWall)
            val beforeChange = requireNotNull(session.flush(changed))
            val beforePause = requireNotNull(session.flush(ListeningClockSample(9_000L, changed.wall.plusSeconds(1))))
            val days = mutableMapOf<Long, Long>()

            recording.recordListening(beforeChange) { days.putAll(it) }
            recording.recordListening(beforePause) { days.putAll(it) }

            assertEquals(mapOf(day to 2_000L, day + 1 to 1_000L, changed.wall.toLocalDate().toEpochDay() to 1_000L), days)
        }
    }

    @Test fun clockChangeOnTheSameElapsedTickStillReanchorsPlayback() = runTest {
        val start = sample(0L, "2026-12-27T04:59:54Z")
        val session = ListeningSession("id", "title", "channel", start)

        assertNull(session.flush(sample(0L, "2026-12-27T04:59:54Z", newYork)))
        val interval = requireNotNull(session.flush(sample(1_000L, "2026-12-27T04:59:55Z", newYork)))
        val days = mutableMapOf<Long, Long>()
        ListeningStatsRecording { 0L }.recordListening(interval) { days.putAll(it) }
        assertEquals(mapOf(LocalDate.of(2026, 12, 26).toEpochDay() to 1_000L), days)
    }

    @Test fun resetWhileStoppedRejectsDelayedFlushAndPlay() = runTest {
        val recording = ListeningStatsRecording { 5_000L }
        val rows = mutableListOf("stored")
        val oldPlay = recording.capturePlay()

        recording.clear { rows.clear() }
        recording.recordListening(interval(1_000L, 5_000L)) { rows += "delayed pause" }
        recording.recordPlay(oldPlay) { rows += "delayed play" }
        assertTrue(rows.isEmpty())

        val newPlay = recording.capturePlay()
        recording.recordPlay(newPlay) { rows += "new play" }
        recording.recordListening(interval(5_000L, 5_500L)) { rows += "${it.values.single()} ms" }
        assertEquals(listOf("new play", "500 ms"), rows)
    }

    @Test fun resetWaitsForAllPartsOfAnInFlightWrite() = runTest {
        val recording = ListeningStatsRecording { 5_000L }
        val resumeWrite = CompletableDeferred<Unit>()
        val rows = mutableListOf<String>()
        val oldWrite = launch(start = CoroutineStart.UNDISPATCHED) {
            recording.recordListening(interval(1_000L, 4_000L)) {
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
            recording.recordListening(interval(1_000L, 5_020L)) { rows += "${it.values.single()} ms" }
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
        recording.recordListening(interval(4_000L, 5_050L)) { rows += "delayed flush" }
        recording.recordListening(interval(5_050L, 5_111L)) { rows += "${it.values.single()} ms" }
        assertEquals(listOf("11 ms"), rows)
    }

    private fun sample(elapsed: Long, instant: String, zone: ZoneId = ZoneOffset.UTC) =
        ListeningClockSample(elapsed, Instant.parse(instant).atZone(zone))

    private fun interval(start: Long, end: Long) =
        ListeningInterval(start, end, Instant.ofEpochMilli(end).atZone(ZoneOffset.UTC))
}
