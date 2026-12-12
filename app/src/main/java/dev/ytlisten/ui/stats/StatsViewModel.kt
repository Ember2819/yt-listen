package dev.ytlisten.ui.stats

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ytlisten.core.ListeningStats
import dev.ytlisten.ui.common.AppViewModel
import dev.ytlisten.ui.common.UiDeps
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

class StatsViewModel(private val deps: UiDeps, private val app: AppViewModel) : ViewModel() {
    /** Null until the first read. */
    val stats: StateFlow<ListeningStats?> = deps.library.listeningStats()
        .map<ListeningStats, ListeningStats?> { it }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    fun reset() = app.perform("Couldn't reset your stats") {
        deps.library.clearListeningStats()
        app.message("Listening stats reset")
    }
}
