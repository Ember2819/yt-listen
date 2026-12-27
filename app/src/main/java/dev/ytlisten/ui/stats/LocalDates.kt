package dev.ytlisten.ui.stats

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.transformLatest
import java.time.LocalDate
import java.time.ZonedDateTime

/** Emits after registration and whenever Android changes the wall clock or time zone. */
internal fun systemClockChanges(context: Context): Flow<Unit> = callbackFlow {
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            trySend(Unit)
        }
    }
    val filter = IntentFilter(Intent.ACTION_TIME_CHANGED).apply { addAction(Intent.ACTION_TIMEZONE_CHANGED) }
    ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    trySend(Unit)
    awaitClose { context.unregisterReceiver(receiver) }
}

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
