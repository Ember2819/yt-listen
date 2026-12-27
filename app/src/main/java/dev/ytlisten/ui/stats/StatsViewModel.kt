package dev.ytlisten.ui.stats

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ytlisten.core.ListeningStats
import dev.ytlisten.ui.common.AppViewModel
import dev.ytlisten.ui.common.UiDeps
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import java.time.LocalDate

class StatsViewModel(private val deps: UiDeps, private val app: AppViewModel, clockChanges: Flow<Unit>) : ViewModel() {
    // End the observation as soon as the screen stops collecting so resume samples the date again.
    internal val stats: StateFlow<DatedListeningStats?> =
        observeDatedStats(localDates(clockChanges), deps.library::listeningStats)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), null)

    fun reset() = app.perform("Couldn't reset your stats") {
        deps.library.clearListeningStats()
        app.message("Listening stats reset")
    }
}

internal data class DatedListeningStats(val date: LocalDate, val stats: ListeningStats)

/** Refresh the listening query on a new date even if its rows have not changed. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun observeDatedStats(
    dates: Flow<LocalDate>,
    readStats: (LocalDate) -> Flow<ListeningStats>,
): Flow<DatedListeningStats?> = dates.transformLatest { date ->
    // Don't display yesterday's numbers under Today while a large history is still being read.
    emit(null)
    readStats(date).collect { emit(DatedListeningStats(date, it)) }
}
