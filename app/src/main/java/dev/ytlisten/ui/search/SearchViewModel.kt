@file:OptIn(FlowPreview::class)

package dev.ytlisten.ui.search

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ytlisten.core.SearchFilter
import dev.ytlisten.core.SearchItem
import dev.ytlisten.ui.common.AppViewModel
import dev.ytlisten.ui.common.UiDeps
import dev.ytlisten.ui.common.attempt
import dev.ytlisten.ui.common.findSupportedLink
import dev.ytlisten.ui.common.friendlyError
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

val SearchItem.key: String
    get() = when (this) {
        is SearchItem.Video -> "v-" + video.id
        is SearchItem.Channel -> "c-" + channel.id
    }

data class SearchResults(
    val items: List<SearchItem> = emptyList(),
    val nextPage: Any? = null,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
    val moreError: String? = null,
)

class SearchViewModel(private val deps: UiDeps, private val app: AppViewModel) : ViewModel() {
    var query by mutableStateOf("")
        private set

    /** The query whose results are showing, or null while composing one. */
    var submitted by mutableStateOf<String?>(null)
        private set

    var filter by mutableStateOf(SearchFilter.ALL)
        private set

    var results by mutableStateOf(SearchResults())
        private set

    /** Last search-tab refocus request that was honoured. */
    var handledFocus = 0

    private val suggestionState = MutableStateFlow<List<String>>(emptyList())
    val suggestions: StateFlow<List<String>> = suggestionState.asStateFlow()

    val recents: StateFlow<List<String>?> = deps.library.recentSearches()
        .map<List<String>, List<String>?> { it }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    private var searchJob: Job? = null
    private var moreJob: Job? = null

    init {
        viewModelScope.launch {
            snapshotFlow { query.trim() }
                .debounce { if (it.isEmpty()) 0L else 220L }
                .distinctUntilChanged()
                .collectLatest { text ->
                    suggestionState.value = if (text.isEmpty() || findSupportedLink(text) != null) {
                        emptyList()
                    } else {
                        attempt { deps.search.suggestions(text) }.getOrDefault(emptyList()).distinct().take(10)
                    }
                }
        }
    }

    fun onQueryChange(value: String) {
        query = value
        if (value.isEmpty()) reset()
    }

    fun reset() {
        searchJob?.cancel()
        moreJob?.cancel()
        query = ""
        submitted = null
        results = SearchResults()
    }

    /** Abandons an edit and goes back to the results that are still loaded. */
    fun revertQuery() {
        query = submitted.orEmpty()
    }

    fun submit(text: String = query) {
        val value = text.trim()
        if (value.isEmpty()) return
        if (findSupportedLink(value) != null) {
            app.openLink(value)
            return
        }
        query = value
        submitted = value
        app.perform("Couldn't remember that search") { deps.library.addRecentSearch(value) }
        load()
    }

    fun selectFilter(value: SearchFilter) {
        if (value == filter) return
        filter = value
        if (submitted != null) load()
    }

    fun clearRecents() = app.perform { deps.library.clearRecentSearches() }

    fun load() {
        val value = submitted ?: return
        searchJob?.cancel()
        moreJob?.cancel()
        results = SearchResults(loading = true)
        val wanted = filter
        searchJob = viewModelScope.launch {
            attempt { deps.search.search(value, wanted) }.fold(
                onSuccess = { page -> results = SearchResults(page.items.distinctBy { it.key }, page.nextPage) },
                onFailure = { results = SearchResults(error = friendlyError(it)) },
            )
        }
    }

    fun loadMore(retry: Boolean = false) {
        val value = submitted ?: return
        val current = results
        val token = current.nextPage ?: return
        if (current.loading || current.loadingMore || (current.moreError != null && !retry)) return
        results = current.copy(loadingMore = true, moreError = null)
        val wanted = filter
        moreJob = viewModelScope.launch {
            attempt { deps.search.search(value, wanted, token) }.fold(
                onSuccess = { page ->
                    val merged = (results.items + page.items).distinctBy { it.key }
                    // A page with nothing new ends paging rather than looping forever.
                    val next = page.nextPage.takeIf { merged.size > results.items.size }
                    results = results.copy(items = merged, nextPage = next, loadingMore = false)
                },
                onFailure = { results = results.copy(loadingMore = false, moreError = friendlyError(it)) },
            )
        }
    }
}
