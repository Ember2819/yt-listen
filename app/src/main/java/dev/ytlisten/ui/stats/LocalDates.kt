package dev.ytlisten.ui.stats

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import java.time.LocalDate
import java.time.ZonedDateTime

/** Reads the date on collection, then waits for the next local day while being collected. */
internal fun localDates(now: () -> ZonedDateTime = { ZonedDateTime.now() }): Flow<LocalDate> = flow {
    while (true) {
        val current = now()
        val date = current.toLocalDate()
        emit(date)
        val instant = current.toInstant()
        val midnight = date.plusDays(1).atStartOfDay().toInstant(current.offset)
        // An offset transition can move midnight or cross a date boundary itself.
        val transition = current.zone.rules.nextTransition(instant)?.instant
        val nextCheck = transition?.let { minOf(it, midnight) } ?: midnight
        delay(nextCheck.toEpochMilli() - instant.toEpochMilli())
    }
}.distinctUntilChanged()
