package dev.ytlisten.core

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ListeningStatsTest {
    private val min = 60_000L
    private fun r(day: Long, id: String, ms: Long, plays: Int = 1, channel: String = "ch") =
        ListenRecord(day, id, "title $id", channel, ms, plays)

    @Test fun emptyHasNothing() {
        assertTrue(ListeningStats.from(emptyList(), today = 100).isEmpty)
        assertEquals(ListeningStats(), ListeningStats.from(emptyList(), today = 100, top = -1))
    }

    @Test fun totalsAndWindows() {
        val s = ListeningStats.from(
            listOf(r(100, "a", 10 * min), r(100, "b", 5 * min), r(95, "a", 20 * min), r(80, "c", 30 * min, channel = "other")),
            today = 100,
        )
        assertEquals(65 * min, s.totalMs)
        assertEquals(15 * min, s.todayMs)
        assertEquals(35 * min, s.weekMs)
        assertEquals(65 * min, s.monthMs)
        assertEquals(4, s.plays)
        assertEquals(3, s.distinctTracks)
        assertEquals(3, s.activeDays)
        assertEquals(80L, s.firstDay)
        assertEquals(14, s.lastDays.size)
        assertEquals(15 * min, s.lastDays.last())
        assertEquals(listOf("a", "c", "b"), s.topTracks.map { it.id })
        assertEquals(listOf("ch", "other"), s.topChannels.map { it.id })
    }

    @Test fun streaks() {
        // Two three-day streaks, with a short listening day in the gap.
        val days = listOf(90L, 91, 92, 97, 98, 99)
        val s = ListeningStats.from(days.map { r(it, "a", 2 * min) } + r(94, "a", 10_000), today = 100)
        assertEquals(3, s.currentStreak)
        assertEquals(3, s.longestStreak)
        // A day under a minute breaks the streak.
        assertEquals(0, ListeningStats.from(listOf(r(100, "a", 30_000)), today = 100).currentStreak)
    }

    @Test fun matchesReferenceForLargeUnorderedHistory() {
        val random = Random(734)
        val records = List(20_000) {
            val day = 19_500L + random.nextInt(505)
            val id = "track-${random.nextInt(1_200)}"
            ListenRecord(
                day = day,
                trackId = id,
                title = if (random.nextInt(10) == 0) " " else "$id on $day",
                channelName = if (random.nextInt(8) == 0) "\t" else "channel-${random.nextInt(400)}",
                listenedMs = if (day % 7 < 2) 0L else random.nextInt(8) * (min / 3),
                plays = random.nextInt(4),
            )
        }
        for (today in listOf(19_500L, 20_000L, 20_006L)) {
            for (top in listOf(0, 1, 5, 23, Int.MAX_VALUE)) {
                assertEquals(
                    "today=$today, top=$top",
                    referenceStats(records, today, top),
                    ListeningStats.from(records, today, top),
                )
            }
        }
        assertEquals(referenceStats(records, today = 20_000, top = 5), ListeningStats.from(records, today = 20_000))
    }

    @Test fun matchesReferenceForTiesAndMixedActivity() {
        val records = listOf(
            r(70, "z", 0, plays = 0, channel = ""),
            r(99, "a", min, plays = 2, channel = "a-channel"),
            ListenRecord(99, "z", "  ", "z-channel", min, 2),
            ListenRecord(99, "z", "Later record on the same day", " \t", 0, 0),
            ListenRecord(98, "z", "Older record later in the input", "", 0, 0),
            r(99, "higher-plays", min, plays = 3, channel = " "),
            r(100, "play-only", 0, channel = "play channel"),
            r(100, "today", min - 1, plays = 0, channel = ""),
            r(101, "future", min, plays = 0, channel = ""),
            r(98, "threshold", min / 2, plays = 0, channel = ""),
            r(98, "threshold", min / 2, plays = 0, channel = ""),
            r(96, "reversed", min, plays = 0, channel = "adjusted"),
            r(96, "reversed", -min, plays = 0, channel = "adjusted"),
        )

        val stats = ListeningStats.from(records, today = 100, top = 2)
        assertEquals(referenceStats(records, today = 100, top = 2), stats)
        assertEquals(listOf("higher-plays", "z"), stats.topTracks.map { it.id })
        assertEquals(TopItem("z", "z", "z-channel", min, 2), stats.topTracks.last())
        assertEquals(listOf("a-channel", "z-channel"), stats.topChannels.map { it.id })
        assertEquals(7, stats.distinctTracks)
        assertEquals(2, stats.currentStreak)
    }

    @Test fun nonEmptyHistoryRejectsNegativeRankingLimit() {
        assertThrows(IllegalArgumentException::class.java) {
            ListeningStats.from(listOf(r(100, "a", min)), today = 100, top = -1)
        }
    }

    // Grouping and stable full sorts mirror the original implementation for comparison.
    private fun referenceStats(records: List<ListenRecord>, today: Long, top: Int): ListeningStats {
        if (records.isEmpty()) return ListeningStats()
        val byDay = records.groupBy { it.day }.mapValues { (_, rows) -> rows.sumOf { it.listenedMs } }
        fun since(days: Int) = byDay.filterKeys { it > today - days && it <= today }.values.sum()
        val active = byDay.filterValues { it >= ListeningStats.STREAK_MIN_MS }.keys.sorted()
        var longest = 0
        var run = 0
        var previousDay: Long? = null
        for (day in active) {
            run = if (previousDay != null && day == previousDay + 1) run + 1 else 1
            longest = maxOf(longest, run)
            previousDay = day
        }
        val activeSet = active.toHashSet()
        var streakDay = if (today in activeSet) today else today - 1
        var streak = 0
        while (streakDay in activeSet) {
            streak++
            streakDay--
        }
        val tracks = records.groupBy { it.trackId }.map { (id, rows) ->
            val latest = rows.maxBy { it.day }
            TopItem(id, latest.title.ifBlank { id }, latest.channelName, rows.sumOf { it.listenedMs }, rows.sumOf { it.plays })
        }
        val channels = records.filter { it.channelName.isNotBlank() }.groupBy { it.channelName }.map { (name, rows) ->
            TopItem(name, name, "", rows.sumOf { it.listenedMs }, rows.sumOf { it.plays })
        }
        fun List<TopItem>.best() = filter { it.listenedMs > 0 }
            .sortedWith(compareByDescending<TopItem> { it.listenedMs }.thenByDescending { it.plays }).take(top)

        return ListeningStats(
            totalMs = byDay.values.sum(),
            todayMs = byDay[today] ?: 0,
            weekMs = since(7),
            monthMs = since(30),
            plays = records.sumOf { it.plays },
            distinctTracks = tracks.count { it.listenedMs > 0 || it.plays > 0 },
            activeDays = byDay.count { it.value > 0 },
            currentStreak = streak,
            longestStreak = longest,
            firstDay = byDay.keys.min(),
            lastDays = (13 downTo 0).map { byDay[today - it] ?: 0L },
            topTracks = tracks.best(),
            topChannels = channels.best(),
        )
    }
}
