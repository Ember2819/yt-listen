package dev.ytlisten.ui.stats

import dev.ytlisten.core.ListenRecord
import dev.ytlisten.core.ListeningStats
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class StatsDateRefreshTest {
    private val zone = ZoneId.of("America/New_York")
    private val date = LocalDate.of(2026, 12, 26)
    private val minute = 60_000L

    @Test fun midnightRefreshesUnchangedRowsAndShiftsTheChartOnce() = runTest {
        val start = date.plusDays(1).atStartOfDay(zone).minusNanos(1_500_000)
        val now = { start.plus(Duration.ofMillis(currentTime)) }
        val today = date.toEpochDay()
        val rows = MutableStateFlow(listOf(record(today), record(today - 6), record(today - 29)))
        var reads = 0
        val observed = observeDatedStats(localDates(now = now)) { rangeEnd ->
            reads++
            rows.map { ListeningStats.from(it, rangeEnd.toEpochDay()) }
        }
        val snapshots = mutableListOf<DatedListeningStats>()
        backgroundScope.launch { observed.filterNotNull().toList(snapshots) }
        runCurrent()
        assertEquals(1, reads)
        val before = snapshots.single()
        assertEquals(date, before.date)
        assertEquals(minute, before.stats.todayMs)
        assertEquals(2 * minute, before.stats.weekMs)
        assertEquals(3 * minute, before.stats.monthMs)

        advanceTimeBy(1)
        runCurrent()
        assertEquals(1, reads)
        advanceTimeBy(1)
        runCurrent()

        assertEquals(2, reads)
        assertEquals(2, snapshots.size)
        val after = snapshots.last()
        assertEquals(date.plusDays(1), after.date)
        assertEquals(0L, after.stats.todayMs)
        assertEquals(minute, after.stats.weekMs)
        assertEquals(2 * minute, after.stats.monthMs)
        assertEquals(listOf(minute, 0L), after.stats.lastDays.takeLast(2))

        rows.value += record(today + 1)
        runCurrent()
        assertEquals(minute, snapshots.last().stats.todayMs)
        assertEquals(2, reads)
    }

    @Test fun restartingObservationReadsTheCurrentDateAfterAnOvernightPause() = runTest {
        var now = date.atTime(23, 59).atZone(zone)
        val rows = listOf(record(date.toEpochDay()))
        var reads = 0
        val observed = observeDatedStats(localDates { now }) { rangeEnd ->
            reads++
            MutableStateFlow(ListeningStats.from(rows, rangeEnd.toEpochDay()))
        }
        val snapshots = mutableListOf<DatedListeningStats>()
        val collection = backgroundScope.launch { observed.filterNotNull().toList(snapshots) }
        runCurrent()
        assertEquals(minute, snapshots.single().stats.todayMs)

        collection.cancelAndJoin()
        now = now.plusMinutes(2)
        advanceTimeBy(2 * minute)
        runCurrent()
        assertEquals(1, reads)

        val resumed = observed.filterNotNull().first()
        assertEquals(date.plusDays(1), resumed.date)
        assertEquals(0L, resumed.stats.todayMs)
        assertEquals(2, reads)
    }

    @Test fun switchingTimeZonesWhileVisibleRefreshesUnchangedHistory() = runTest {
        val instant = date.atTime(20, 0).atZone(zone).toInstant()
        var currentZone = zone
        val now = { instant.plusMillis(currentTime).atZone(currentZone) }
        val today = date.toEpochDay()
        val rows = listOf(record(today), record(today - 6), record(today - 29))
        val clockChanges = MutableSharedFlow<Unit>(replay = 1)
        clockChanges.emit(Unit)
        val snapshots = mutableListOf<DatedListeningStats>()
        backgroundScope.launch {
            observeDatedStats(localDates(clockChanges, now)) { rangeEnd ->
                MutableStateFlow(ListeningStats.from(rows, rangeEnd.toEpochDay()))
            }.filterNotNull().toList(snapshots)
        }
        runCurrent()
        assertEquals(date, snapshots.single().date)
        assertEquals(minute, snapshots.single().stats.todayMs)

        currentZone = ZoneId.of("Europe/London")
        clockChanges.emit(Unit)
        runCurrent()

        assertEquals(2, snapshots.size)
        val after = snapshots.last()
        assertEquals(date.plusDays(1), after.date)
        assertEquals(0L, after.stats.todayMs)
        assertEquals(minute, after.stats.weekMs)
        assertEquals(2 * minute, after.stats.monthMs)
        assertEquals(listOf(minute, 0L), after.stats.lastDays.takeLast(2))
        assertEquals(3 * minute, after.stats.totalMs)
        assertEquals(3, after.stats.plays)
    }

    @Test fun slowDateRefreshHidesYesterdayAndCancelsAReplacedQuery() = runTest {
        val dates = MutableStateFlow(date)
        val rows = listOf(record(date.toEpochDay()))
        val snapshots = mutableListOf<DatedListeningStats?>()
        backgroundScope.launch {
            observeDatedStats(dates) { day ->
                flow {
                    if (day != date) delay(5_000)
                    emit(ListeningStats.from(rows, day.toEpochDay()))
                }
            }.toList(snapshots)
        }
        runCurrent()
        assertEquals(minute, snapshots.last()?.stats?.todayMs)

        dates.value = date.plusDays(1)
        runCurrent()
        assertNull(snapshots.last())
        advanceTimeBy(4_000)
        dates.value = date.plusDays(2)
        runCurrent()
        advanceTimeBy(1_500)
        assertNull(snapshots.last())
        advanceTimeBy(3_500)
        runCurrent()
        assertEquals(listOf(date, date.plusDays(2)), snapshots.mapNotNull { it?.date })
        assertEquals(0L, snapshots.last()?.stats?.todayMs)
    }

    @Test fun correctingTheClockOnTheSameDateReschedulesMidnight() = runTest {
        val start = date.atTime(23, 0).atZone(zone)
        var correctionMs = 0L
        val clockChanges = MutableSharedFlow<Unit>(replay = 1)
        clockChanges.emit(Unit)
        val dates = mutableListOf<LocalDate>()
        backgroundScope.launch {
            localDates(clockChanges) { start.plus(Duration.ofMillis(currentTime + correctionMs)) }.toList(dates)
        }
        runCurrent()
        assertEquals(listOf(date), dates)

        correctionMs = 45 * minute
        clockChanges.emit(Unit)
        runCurrent()
        assertEquals(listOf(date), dates)

        advanceTimeBy(15 * minute)
        runCurrent()
        assertEquals(listOf(date, date.plusDays(1)), dates)
    }

    @Test fun springTransitionReachesNextDateIn23Hours() = assertDayLength(LocalDate.of(2026, 3, 8), 23)

    @Test fun fallTransitionReachesNextDateIn25Hours() = assertDayLength(LocalDate.of(2026, 11, 1), 25)

    private fun assertDayLength(date: LocalDate, hours: Long) = runTest {
        val start = date.atStartOfDay(zone)
        val observed = localDates { start.plus(Duration.ofMillis(currentTime)) }

        assertEquals(listOf(date, date.plusDays(1)), observed.take(2).toList())
        assertEquals(Duration.ofHours(hours).toMillis(), currentTime)
    }

    private fun record(day: Long) = ListenRecord(day, "a", "Track", "Channel", minute, 1)
}
