package dev.ytlisten.ui.stats

import java.time.LocalDate
import java.time.ZonedDateTime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.transformLatest

/** Each clock update restarts the wait for the next local day, even if the date stays the same. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun localDates(
    clockChanges: Flow<Unit> = flowOf(Unit),
    now: () -> ZonedDateTime = { ZonedDateTime.now() },
): Flow<LocalDate> = clockChanges.transformLatest {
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
