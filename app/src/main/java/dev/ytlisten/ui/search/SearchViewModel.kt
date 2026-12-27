package dev.ytlisten.ui.search

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ytlisten.core.ChannelItem
import dev.ytlisten.core.SavedChannel
import dev.ytlisten.core.SearchFilter
import dev.ytlisten.core.SearchItem
import dev.ytlisten.ui.common.AppViewModel
import dev.ytlisten.ui.common.UiDeps
import dev.ytlisten.ui.common.attempt
import dev.ytlisten.ui.common.findSupportedLink
import dev.ytlisten.ui.common.friendlyError
import dev.ytlisten.ui.common.loadNextPages
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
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
    val pagingPaused: Boolean = false,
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

    var suggestions by mutableStateOf<List<String>>(emptyList())
        private set

    val recents: StateFlow<List<String>?> = deps.library.recentSearches()
        .map<List<String>, List<String>?> { it }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /** Null until saved-channel membership has loaded. */
    val savedChannelIds: StateFlow<Set<String>?> = deps.library.channels()
        .map<List<SavedChannel>, Set<String>?> { channels -> channels.mapTo(HashSet()) { it.id } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000, replayExpirationMillis = 0), null)

    private var suggestionJob: Job? = null
    private var searchJob: Job? = null
    private var moreJob: Job? = null
    private val consumedPages = mutableSetOf<Any>()

    fun onQueryChange(value: String) {
        val text = value.trim()
        if (text.isEmpty()) {
            reset()
            return
        }
        val previous = query.trim()
        query = value
        if (text == previous) return

        clearSuggestions()
        if (text == submitted) return
        moreJob?.cancel()
        if (results.loadingMore) results = results.copy(loadingMore = false)
        if (findSupportedLink(text) != null) return

        suggestionJob = viewModelScope.launch {
            delay(220)
            val matches = attempt { deps.search.suggestions(text) }.getOrDefault(emptyList())
            ensureActive()
            suggestions = matches.distinct().take(10)
        }
    }

    private fun clearSuggestions() {
        suggestionJob?.cancel()
        suggestions = emptyList()
    }

    fun reset() {
        clearSuggestions()
        searchJob?.cancel()
        moreJob?.cancel()
        consumedPages.clear()
        query = ""
        submitted = null
        results = SearchResults()
    }

    /** Abandons an edit and goes back to the results that are still loaded. */
    fun revertQuery() {
        onQueryChange(submitted.orEmpty())
    }

    fun submit(text: String = query) {
        val value = text.trim()
        if (value.isEmpty()) return
        if (findSupportedLink(value) != null) {
            app.openLink(value)
            return
        }
        clearSuggestions()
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

    fun removeRecent(query: String) = app.perform("Couldn't remove that search") {
        deps.library.removeRecentSearch(query)
    }

    fun clearRecents() = app.perform { deps.library.clearRecentSearches() }

    fun saveChannel(channel: ChannelItem) {
        val savedIds = savedChannelIds.value ?: return
        if (channel.id !in savedIds) app.saveChannel(channel)
    }

    fun retrySearch() {
        if (results.error != null && query.trim() == submitted) load()
    }

    private fun load() {
        val value = submitted ?: return
        searchJob?.cancel()
        moreJob?.cancel()
        consumedPages.clear()
        results = SearchResults(loading = true)
        val wanted = filter
        searchJob = viewModelScope.launch {
            val firstPage = attempt { deps.search.search(value, wanted) }
            ensureActive()
            firstPage.fold(
                onSuccess = { page -> results = SearchResults(page.items.distinctBy { it.key }, page.nextPage) },
                onFailure = { results = SearchResults(error = friendlyError(it)) },
            )
        }
    }

    fun loadMore(manual: Boolean = false) {
        val value = submitted ?: return
        if (query.trim() != value) return
        val current = results
        val firstToken = current.nextPage ?: return
        if (current.loading || current.loadingMore) return
        val needsManual = current.moreError != null || current.pagingPaused
        if (manual != needsManual) return
        results = current.copy(loadingMore = true)
        val wanted = filter
        moreJob = viewModelScope.launch {
            loadNextPages(
                current.items, firstToken, consumedPages, SearchItem::key,
                fetch = { deps.search.search(value, wanted, it) },
            ) { page, loadingMore, paused ->
                results = SearchResults(page.items, page.nextPage, loadingMore = loadingMore, pagingPaused = paused)
            }.onFailure {
                results = results.copy(loadingMore = false, moreError = friendlyError(it))
            }
        }
    }
}
