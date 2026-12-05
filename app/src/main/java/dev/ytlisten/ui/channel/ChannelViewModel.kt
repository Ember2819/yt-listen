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
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

    var selecting by mutableStateOf(false)
        private set
    var selection by mutableStateOf<Set<String>>(emptySet())
        private set

    private val resolvedId = MutableStateFlow(channelId)

    /** The saved record for this channel, or null when it is not saved. */
    val saved: StateFlow<SavedChannel?> = combine(deps.library.channels(), resolvedId) { channels, id ->
        channels.firstOrNull { it.id == id }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    init {
        load()
    }

    fun load() {
        error = null
        viewModelScope.launch {
            attempt { deps.search.channel(channelId) }.fold(
                onSuccess = {
                    details = it
                    resolvedId.value = it.channel.id
                    videos = it.videos.items.distinctBy { video -> video.id }
                    nextPage = it.videos.nextPage
                },
                onFailure = { error = friendlyError(it) },
            )
        }
    }

    fun loadMore(retry: Boolean = false) {
        val id = details?.channel?.id ?: return
        val token = nextPage ?: return
        if (loadingMore || (moreError != null && !retry)) return
        loadingMore = true
        moreError = null
        viewModelScope.launch {
            attempt { deps.search.channelVideos(id, token) }.fold(
                onSuccess = { page ->
                    val merged = (videos + page.items).distinctBy { it.id }
                    nextPage = page.nextPage.takeIf { merged.size > videos.size }
                    videos = merged
                },
                onFailure = { moreError = friendlyError(it) },
            )
            loadingMore = false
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
        selecting = true
        if (initial != null) selection = selection + initial
    }

    fun stopSelecting() {
        selecting = false
        selection = emptySet()
    }

    fun toggle(id: String) {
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
