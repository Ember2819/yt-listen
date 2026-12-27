package dev.ytlisten.core

import org.junit.Assert.assertEquals
import org.junit.Test

class LrcTest {
    private fun line(timeMs: Long, text: String) = LyricLine(timeMs, text)

    @Test fun parsesSecondsCentisecondsMillisecondsAndSloppyForms() {
        val lines = Lrc.parse("[00:07]Hi\n[0:5.2]One digit\n[00:12.34]Hello\n[01:02.005]World")
        assertEquals(
            listOf(line(5200, "One digit"), line(7000, "Hi"), line(12340, "Hello"), line(62005, "World")),
            lines,
        )
    }

    @Test fun parsesMinutesPastAnHourAndTheColonFractionSeparator() {
        val lines = Lrc.parse("[123:45:67]Long\n[01:02:34]Sloppy")
        assertEquals(listOf(line(62340, "Sloppy"), line(7425670, "Long")), lines)
    }

    @Test fun repeatsALineOncePerTimestamp() {
        assertEquals(
            listOf(line(12000, "Chorus"), line(100000, "Chorus")),
            Lrc.parse("[00:12.00][01:40.00]Chorus"),
        )
    }

    @Test fun sortsWhateverOrderTheFileHasAndKeepsSameTimeLinesInFileOrder() {
        val lines = Lrc.parse("[00:30.00]C\n[00:10.00]A\n[00:10.00]B\n[00:20.00]B2")
        assertEquals(
            listOf(line(10000, "A"), line(10000, "B"), line(20000, "B2"), line(30000, "C")),
            lines,
        )
    }

    @Test fun dropsMetadataCommentsAndUntimedText() {
        val lines = Lrc.parse(
            """
            [ti:Song]
            [ar:Artist]
            [al:Album]
            [by:Someone]
            [length:03:12]
            [not-a-time]tag shaped text
            plain text without any timestamp
            [00:10.00]Real line
            """.trimIndent(),
        )
        assertEquals(listOf(line(10000, "Real line")), lines)
    }

    @Test fun dropsBlankTextAndStripsEnhancedWordTags() {
        val lines = Lrc.parse("[00:33.10]\n[00:10.00]<00:10.00>Word <00:10.50>up\n[00:20.00]   ")
        assertEquals(listOf(line(10000, "Word up")), lines)
    }

    @Test fun positiveOffsetShowsLinesSoonerAndNegativeLater() {
        assertEquals(
            listOf(line(9500, "A"), line(19500, "B")),
            Lrc.parse("[offset:+500]\n[00:10.00]A\n[00:20.00]B"),
        )
        assertEquals(
            listOf(line(11000, "A")),
            Lrc.parse("[offset:-1000]\n[00:10.00]A"),
        )
    }

    @Test fun readsTheOffsetTagCaseInsensitivelyWithWhitespace() {
        assertEquals(
            listOf(line(9750, "A")),
            Lrc.parse("[ offset : 250 ]\n[00:10.00]A"),
        )
    }

    @Test fun floorsTimesShiftedBeforeZero() {
        assertEquals(listOf(line(0, "Early")), Lrc.parse("[offset:30000]\n[00:10.00]Early"))
    }

    @Test fun removesExactDuplicatesButKeepsDifferentTextAtTheSameTime() {
        assertEquals(
            listOf(line(12000, "Line"), line(12000, "Other")),
            Lrc.parse("[00:12.00]Line\n[00:12.00]Line\n[00:12.00]Other"),
        )
    }

    @Test fun survivesBomCrlfAndJunkWithoutProducingLines() {
        assertEquals(listOf(line(5000, "A"), line(10000, "B")), Lrc.parse("\uFEFF[00:05.00]A\r\n[00:10.00]B\r\n"))
        assertEquals(emptyList<LyricLine>(), Lrc.parse(""))
        assertEquals(emptyList<LyricLine>(), Lrc.parse("  \r\n \n"))
        assertEquals(emptyList<LyricLine>(), Lrc.parse("garbage\n[12:xx]bad\n[abc:def]no\n[00:1a.2]half bad"))
    }

    @Test fun skipsInvalidSecondsAndOverflowingTimestamps() {
        assertEquals(
            listOf(line(500, "Good")),
            Lrc.parse("[00:60]bad\n[9999999999999999999999:00]bad\n   [00:00.5]Good"),
        )
    }

    @Test fun findsTheActiveLineAtBoundariesAndBeforeTheFirst() {
        val lines = Lrc.parse("[00:10.00]A\n[00:20.00]B\n[00:30.00]C")
        assertEquals(-1, Lrc.activeIndex(lines, 0))
        assertEquals(-1, Lrc.activeIndex(lines, 9999))
        assertEquals(0, Lrc.activeIndex(lines, 10000))
        assertEquals(0, Lrc.activeIndex(lines, 19999))
        assertEquals(1, Lrc.activeIndex(lines, 20000))
        assertEquals(2, Lrc.activeIndex(lines, 45000))
        assertEquals(-1, Lrc.activeIndex(emptyList(), 1000))
    }

    @Test fun binarySearchStaysCorrectOnALongSortedList() {
        val lines = (0 until 1000).map { LyricLine(it * 1000L, "Line $it") }
        assertEquals(-1, Lrc.activeIndex(lines, -1))
        assertEquals(0, Lrc.activeIndex(lines, 0))
        assertEquals(499, Lrc.activeIndex(lines, 499_500))
        assertEquals(999, Lrc.activeIndex(lines, Long.MAX_VALUE))
    }

    @Test fun allRowsAtTheActiveTimestampStayCurrentUntilTheNextTimestamp() {
        val lines = Lrc.parse("[00:02]Start\n[00:04]North entrance\n[00:04]Ground floor\n[00:08]Exit")
        assertEquals(IntRange.EMPTY, Lrc.activeRows(lines, 1_999))
        assertEquals(0..0, Lrc.activeRows(lines, 3_999))
        assertEquals(1..2, Lrc.activeRows(lines, 4_000))
        assertEquals(1..2, Lrc.activeRows(lines, 7_999))
        assertEquals(3..3, Lrc.activeRows(lines, 8_000))
        assertEquals(IntRange.EMPTY, Lrc.activeRows(emptyList(), 4_000))
    }

    @Test fun offsetCanMakeSeveralRowsCurrentAtTheStart() {
        val lines = Lrc.parse("[offset:2000]\n[00:01]North entrance\n[00:02]Ground floor\n[00:03]Exit")
        assertEquals(0..1, Lrc.activeRows(lines, 0))
        assertEquals(2..2, Lrc.activeRows(lines, 1_000))
    }
}
