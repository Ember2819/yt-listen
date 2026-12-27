package dev.ytlisten.data

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class ListeningDaysTest {
    private val zone = ZoneId.of("America/New_York")
    private val day = LocalDate.of(2026, 12, 27)
    private val midnight = day.atStartOfDay(zone)

    @Test fun splitAcrossLocalMidnightWithoutLosingMilliseconds() {
        assertEquals(
            mapOf(day.toEpochDay() - 1 to 7_123L, day.toEpochDay() to 2_877L),
            listeningByDay(midnight.plusNanos(2_877_000_000), 10_000L),
        )
    }

    @Test fun intervalEndingAtMidnightBelongsToThePreviousDay() {
        assertEquals(mapOf(day.toEpochDay() - 1 to 10_000L), listeningByDay(midnight, 10_000L))
    }

    @Test fun bothOccurrencesOfRepeatedHourCountOnTheSameDay() {
        val end = ZonedDateTime.of(2026, 11, 1, 1, 30, 0, 0, zone).withLaterOffsetAtOverlap()
        assertEquals(mapOf(end.toLocalDate().toEpochDay() to 7_200_000L), listeningByDay(end, 7_200_000L))
    }

    @Test fun springTimeChangeDoesNotAddAnHour() {
        val end = ZonedDateTime.of(2026, 3, 8, 3, 30, 0, 0, zone)
        val today = end.toLocalDate().toEpochDay()
        assertEquals(mapOf(today - 1 to 1_800_000L, today to 9_000_000L), listeningByDay(end, 10_800_000L))
    }

    @Test fun afterMidnightRollbackCountsOnlyTheRepeatedPartOfThePreviousDay() {
        val stJohns = ZoneId.of("America/St_Johns")
        val end = Instant.parse("2010-11-07T02:31:11Z").atZone(stJohns)
        val november6 = LocalDate.of(2010, 11, 6).toEpochDay()
        assertEquals(mapOf(november6 to 10_000L), listeningByDay(end, 10_000L))
    }

    @Test fun midnightRollbackAddsBothOccurrencesOfNovember7() {
        val stJohns = ZoneId.of("America/St_Johns")
        val end = Instant.parse("2010-11-07T03:30:02Z").atZone(stJohns)
        val november7 = LocalDate.of(2010, 11, 7).toEpochDay()
        assertEquals(
            mapOf(november7 - 1 to 3_540_000L, november7 to 8_000L),
            listeningByDay(end, 3_548_000L),
        )
    }
}
