package dev.ytlisten.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ListeningStatsTest {
    private val min = 60_000L
    private fun r(day: Long, id: String, ms: Long, plays: Int = 1, channel: String = "ch") =
        ListenRecord(day, id, "title $id", channel, ms, plays)

    @Test fun emptyHasNothing() {
        assertTrue(ListeningStats.from(emptyList(), today = 100).isEmpty)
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
        // 90..92 (3 days), 97..99 (3 days, ending yesterday), 99 has a short day that still counts.
        val days = listOf(90L, 91, 92, 97, 98, 99)
        val s = ListeningStats.from(days.map { r(it, "a", 2 * min) } + r(94, "a", 10_000), today = 100)
        assertEquals(3, s.currentStreak)
        assertEquals(3, s.longestStreak)
        // A day under a minute breaks the streak.
        assertEquals(0, ListeningStats.from(listOf(r(100, "a", 30_000)), today = 100).currentStreak)
    }
}
