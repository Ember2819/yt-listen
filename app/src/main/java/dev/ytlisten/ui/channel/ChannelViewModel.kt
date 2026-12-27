@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.ytlisten.ui.channel

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ytlisten.core.ChannelDetails
import dev.ytlisten.core.SavedChannel
import dev.ytlisten.core.VideoItem
import dev.ytlisten.ui.common.AppViewModel
import dev.ytlisten.ui.common.UiDeps
import dev.ytlisten.ui.common.attempt
import dev.ytlisten.ui.common.friendlyError
import dev.ytlisten.ui.common.loadNextPages
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class ChannelViewModel(
    private val channelId: String,
    private val deps: UiDeps,
    private val app: AppViewModel,
) : ViewModel() {
    var details by mutableStateOf<ChannelDetails?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var videos by mutableStateOf<List<VideoItem>>(emptyList())
        private set
    var nextPage by mutableStateOf<Any?>(null)
        private set
    var loadingMore by mutableStateOf(false)
        private set
    var moreError by mutableStateOf<String?>(null)
        private set
    var pagingPaused by mutableStateOf(false)
        private set

    var selecting by mutableStateOf(false)
        private set
    var selection by mutableStateOf<Set<String>>(emptySet())
        private set

    private val resolvedId = MutableStateFlow(channelId)
    private var loadJob: Job? = null
    private var moreJob: Job? = null
    private val consumedPages = mutableSetOf<Any>()

    /** The saved record for this channel, or null when it is not saved. */
    val saved: StateFlow<SavedChannel?> = combine(deps.library.channels(), resolvedId) { channels, id ->
        channels.firstOrNull { it.id == id }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    init {
        load()
    }

    fun load() {
        loadJob?.cancel()
        moreJob?.cancel()
        loading = true
        loadingMore = false
        error = null
        loadJob = viewModelScope.launch {
            val request = attempt { deps.search.channel(channelId) }
            ensureActive()
            request.fold(
                onSuccess = {
                    details = it
                    resolvedId.value = it.channel.id
                    consumedPages.clear()
                    videos = it.videos.items.distinctBy { video -> video.id }
                    nextPage = it.videos.nextPage
                    moreError = null
                    pagingPaused = false
                    if (videos.isEmpty()) {
                        stopSelecting()
                    } else if (selection.isNotEmpty()) {
                        selection = selection.intersect(videos.map { video -> video.id })
                    }
                },
                onFailure = { error = friendlyError(it) },
            )
            loading = false
        }
    }

    fun loadMore(retry: Boolean = false) {
        val id = details?.channel?.id ?: return
        val token = nextPage ?: return
        if (loading || loadingMore || (!retry && (moreError != null || pagingPaused))) return
        loadingMore = true
        val current = videos
        moreJob = viewModelScope.launch {
            loadNextPages(
                current, token, consumedPages, VideoItem::id,
                fetch = { deps.search.channelVideos(id, it) },
            ) { page, keepLoading, paused ->
                videos = page.items
                nextPage = page.nextPage
                moreError = null
                pagingPaused = paused
                loadingMore = keepLoading
            }.onFailure {
                moreError = friendlyError(it)
                pagingPaused = false
                loadingMore = false
            }
        }
    }

    fun toggleSaved() {
        val channel = details?.channel ?: return
        val record = saved.value
        if (record == null) {
            app.saveChannel(channel)
        } else {
            app.perform("Couldn't remove the channel") {
                deps.library.removeChannel(record.id)
                app.message("Removed ${record.name}", "Undo", 4500) {
                    app.perform { deps.library.saveChannel(channel, record.autoDownload) }
                }
            }
        }
    }

    fun setAutoAdd(enabled: Boolean) {
        val id = saved.value?.id ?: return
        app.perform { deps.library.setChannelAutoDownload(id, enabled) }
    }

    fun startSelecting(initial: String? = null) {
        if (videos.isEmpty()) return
        selecting = true
        if (initial != null && videos.any { it.id == initial }) selection = selection + initial
    }

    fun stopSelecting() {
        selecting = false
        selection = emptySet()
    }

    fun toggle(id: String) {
        if (videos.none { it.id == id }) return
        selection = if (id in selection) selection - id else selection + id
    }

    fun toggleAll() {
        selection = if (selection.size == videos.size) emptySet() else videos.mapTo(HashSet()) { it.id }
    }

    fun addSelected() {
        app.addAll(videos.filter { it.id in selection })
        stopSelecting()
    }
}
