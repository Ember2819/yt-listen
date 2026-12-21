package dev.ytlisten.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChaptersTest {
    private fun read(description: String, durationSec: Long = 7200) =
        Chapters.of(emptyList(), description, durationSec).map { it.startMs / 1000 to it.title }

    @Test fun readsTheUsualWaysOfWritingThem() {
        assertEquals(listOf(0L to "Intro", 90L to "Artist - Song", 3723L to "Outro"), read("Hello!\n\n0:00 Intro\n01:30 Artist - Song\n1:02:03 Outro\n\nSubscribe"))
        assertEquals(listOf(0L to "One", 60L to "Two (Live)", 120L to "Three"), read("[00:00] One\n[01:00] - Two (Live)\n[02:00] | Three"))
        assertEquals(listOf(0L to "One", 60L to "Two", 120L to "Three"), read("1. One (0:00)\n2. Two (1:00)\n3. Three (2:00)"))
        assertEquals(listOf(0L to "One", 60L to "Two", 120L to "Three"), read("0:00 - 1:00 One\n1:00 - 2:00 Two\n2:00 - 3:00 Three"))
        assertEquals(listOf(0L to "One", 60L to "Two", 5400L to "Three"), read("01. 00:00 One\n02. 01:00 Two\n03. 90:00 Three"))
    }

    @Test fun readsHtml() {
        val html = """<a href="https://x/watch?v=a&amp;t=0">0:00</a> Rock &amp; Roll<br><a href="#">1:00</a> It&#39;s on<br/><a href="#">2:00</a> End"""
        assertEquals(listOf(0L to "Rock & Roll", 60L to "It's on", 120L to "End"), read(html))
    }

    @Test fun otherTimesAreNotChapters() {
        assertTrue(read("My favourite part is at 1:23, and 4:56 too").isEmpty())
        assertTrue(read("0:00 Start\n5:00 End").isEmpty()) // too few to be sure
        assertTrue(read("Live at 20:30\nDoors 19:00\nCurfew 23:00").isEmpty())
        assertTrue(read("0:00\n1:00\n2:00").isEmpty())
        assertTrue(read("").isEmpty())
    }

    @Test fun stopsWhereTheListDoes() {
        assertEquals(3, read("0:00 A\n1:00 B\n2:00 C\n0:30 is the best bit\n3:00 D").size)
        assertEquals(listOf(0L to "A", 60L to "B"), read("0:00 A\n1:00 B\n2:00 C", durationSec = 100))
    }

    @Test fun theVideosOwnListWins() {
        val own = listOf(Chapter(60_000, " Two "), Chapter(0, "One"), Chapter(60_000, "Again"), Chapter(9_000_000, "Past the end"))
        assertEquals(listOf(Chapter(0, "One"), Chapter(60_000, "Two")), Chapters.of(own, "0:00 A\n1:00 B\n2:00 C", 7200))
        assertEquals(3, Chapters.of(own.take(1), "0:00 A\n1:00 B\n2:00 C", 7200).size)
    }

    @Test fun findsTheOnePlaying() {
        val list = listOf(Chapter(1_000, "One"), Chapter(60_000, "Two"))
        assertEquals(listOf(-1, 0, 0, 1, 1), listOf(0L, 1_000, 59_999, 60_000, 999_999).map { Chapters.indexAt(list, it) })
    }
}
