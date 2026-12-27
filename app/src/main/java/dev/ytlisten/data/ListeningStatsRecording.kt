package dev.ytlisten.data

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.ZonedDateTime
import java.util.concurrent.atomic.AtomicLong

internal data class ListeningClockSample(val elapsed: Long, val wall: ZonedDateTime)

internal data class ListeningInterval(val startElapsed: Long, val endElapsed: Long, val wallEnd: ZonedDateTime)

internal class ListeningSession(
    val id: String,
    val title: String,
    val channel: String,
    private var previous: ListeningClockSample,
) {
    fun flush(now: ListeningClockSample): ListeningInterval? {
        val start = previous
        previous = now
        val ms = now.elapsed - start.elapsed
        if (ms <= 0) return null
        // Apply the new clock only to playback after this checkpoint.
        val wallEnd = start.wall.toInstant().plusMillis(ms).atZone(start.wall.zone)
        return ListeningInterval(start.elapsed, now.elapsed, wallEnd)
    }
}

/** Split elapsed playback at local midnight and at zone transitions, where the date can also change. */
internal fun listeningByDay(end: ZonedDateTime, ms: Long): Map<Long, Long> {
    val days = mutableMapOf<Long, Long>()
    val until = end.toInstant()
    val rules = end.zone.rules
    var cursor = until.minusMillis(ms)
    while (cursor < until) {
        val local = cursor.atZone(end.zone)
        val date = local.toLocalDate()
        // This offset applies until the next transition. Resolving midnight in the zone can
        // pick an earlier occurrence of midnight when a rollback repeats part of a date.
        val midnight = date.plusDays(1).atStartOfDay().toInstant(local.offset)
        val transition = rules.nextTransition(cursor)?.instant
        val next = minOf(until, midnight, transition ?: until)
        val day = date.toEpochDay()
        val elapsed = next.toEpochMilli() - cursor.toEpochMilli()
        days[day] = days.getOrDefault(day, 0L) + elapsed
        cursor = next
    }
    return days
}

/** Orders stats writes with resets in the process that owns playback and the library. */
internal class ListeningStatsRecording(private val elapsedRealtime: () -> Long) {
    private val writes = Mutex()
    private val playSequence = AtomicLong()
    private var clearedThroughPlay = 0L
    private var clearedAt = 0L

    // Capture before dispatching the write. A play can share a clock tick with a reset.
    fun capturePlay(): Long = playSequence.incrementAndGet()

    suspend fun recordPlay(sequence: Long, write: suspend () -> Unit) = writes.withLock {
        if (sequence <= clearedThroughPlay) return@withLock
        write()
    }

    suspend fun recordListening(interval: ListeningInterval, write: suspend (Map<Long, Long>) -> Unit) = writes.withLock {
        val ms = interval.endElapsed - maxOf(interval.startElapsed, clearedAt)
        if (ms <= 0) return@withLock
        write(listeningByDay(interval.wallEnd, ms))
    }

    suspend fun clear(delete: suspend () -> Unit) = writes.withLock {
        val throughPlay = playSequence.get()
        val at = elapsedRealtime()
        // Once deletion starts, publish its cutoff even if the caller leaves the screen.
        withContext(NonCancellable) {
            delete()
            clearedThroughPlay = throughPlay
            clearedAt = at
        }
    }
}
