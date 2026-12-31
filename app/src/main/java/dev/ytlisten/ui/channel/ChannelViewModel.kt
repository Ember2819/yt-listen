@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.ytlisten.ui.channel

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ytlisten.core.ChannelDetails
import dev.ytlisten.core.SavedChannel
import dev.ytlisten.core.VideoItem
import dev.ytlisten.core.XId
import dev.ytlisten.ui.common.AppViewModel
import dev.ytlisten.ui.common.UiDeps
import dev.ytlisten.ui.common.attempt
import dev.ytlisten.ui.common.friendlyError
import dev.ytlisten.ui.common.loadNextPages
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Which of a channel's items to list. An account on X lists everything it posts together, so one kind is picked out of
 * that; YouTube has a list of each.
 */
enum class UploadKind(val label: String) { ALL("All"), VIDEOS("Videos"), LIVESTREAMS("Livestreams") }

/** Stands for the first page of a list that hasn't been opened. */
private object FirstPage

/** Pages without anything of the chosen kind to read before asking whether to go on. */
private const val MAX_BARREN_PAGES = 3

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

    /** One of the channel's lists and how far it has been read. */
    private class Listing {
        var items by mutableStateOf<List<VideoItem>>(emptyList())
        var nextPage by mutableStateOf<Any?>(null)
        var loadingMore by mutableStateOf(false)
        var moreError by mutableStateOf<String?>(null)
        var pagingPaused by mutableStateOf(false)
        val consumedPages = mutableSetOf<Any>()
        var barrenPages = 0
        var job: Job? = null

        fun reset(items: List<VideoItem>, nextPage: Any?) {
            this.items = items.distinctBy { it.id }
            this.nextPage = nextPage
            moreError = null
            pagingPaused = false
            consumedPages.clear()
            barrenPages = 0
        }

        fun cancel() {
            job?.cancel()
            loadingMore = false
        }
    }

    private val onX = XId.isAccount(channelId)
    val kinds: List<UploadKind> = if (onX) UploadKind.entries else listOf(UploadKind.VIDEOS, UploadKind.LIVESTREAMS)
    var kind by mutableStateOf(kinds.first())
        private set
    private val uploads = Listing()
    private val livestreams = Listing()
    private val listing get() = if (!onX && kind == UploadKind.LIVESTREAMS) livestreams else uploads

    val videos get() = listing.items
    /** The loaded [videos] of the chosen [kind]. */
    val shown by derivedStateOf { if (onX) videos.filter { it.isKind(kind) } else videos }
    /** Those that can be added to the library. A stream has to end first. */
    val addable by derivedStateOf { shown.filterNot { it.isLive } }
    val nextPage get() = listing.nextPage
    val loadingMore get() = listing.loadingMore
    val moreError get() = listing.moreError
    val pagingPaused get() = listing.pagingPaused

    var selecting by mutableStateOf(false)
        private set
    var selection by mutableStateOf<Set<String>>(emptySet())
        private set

    private var loadJob: Job? = null

    /** Null until saved-channel membership has loaded. */
    val savedChannels: StateFlow<List<SavedChannel>?> = deps.library.channels()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000, replayExpirationMillis = 0), null)

    init {
        load()
    }

    fun load() {
        loadJob?.cancel()
        uploads.cancel()
        livestreams.cancel()
        loading = true
        error = null
        loadJob = viewModelScope.launch {
            val request = attempt { deps.search.channel(channelId) }
            ensureActive()
            request.fold(
                onSuccess = {
                    details = it
                    uploads.reset(it.videos.items, it.videos.nextPage)
                    livestreams.reset(emptyList(), FirstPage)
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
        val list = listing
        val token = list.nextPage ?: return
        if (loading || list.loadingMore || (!retry && (list.moreError != null || list.pagingPaused))) return
        list.loadingMore = true
        if (retry) list.barrenPages = 0
        list.job = viewModelScope.launch {
            loadNextPages(
                list.items, token, list.consumedPages, VideoItem::id,
                fetch = {
                    val page = it.takeIf { it != FirstPage }
                    if (list === livestreams) deps.search.channelLivestreams(id, page) else deps.search.channelVideos(id, page)
                },
            ) { page, keepLoading, paused ->
                val before = list.items.count { it.isWanted() }
                list.items = page.items
                list.nextPage = page.nextPage
                list.moreError = null
                list.barrenPages = if (list.items.count { it.isWanted() } > before) 0 else list.barrenPages + 1
                list.pagingPaused = paused || (!keepLoading && page.nextPage != null && list.barrenPages >= MAX_BARREN_PAGES)
                list.loadingMore = keepLoading
            }.onFailure {
                list.moreError = friendlyError(it)
                list.pagingPaused = false
                list.loadingMore = false
            }
        }
    }

    private fun VideoItem.isWanted() = !onX || isKind(kind)

    fun selectKind(value: UploadKind) {
        if (value == kind) return
        kind = value
        if (onX) {
            uploads.barrenPages = 0
            uploads.pagingPaused = false
        }
        stopSelecting()
    }

    fun setSaved(shouldSave: Boolean) {
        val channel = details?.channel ?: return
        val channels = savedChannels.value ?: return
        val record = channels.firstOrNull { it.id == channel.id }
        if (shouldSave) {
            if (record == null) app.saveChannel(channel)
        } else if (record != null) {
            app.perform("Couldn't remove the channel") {
                deps.library.removeChannel(record.id)
                app.message("Removed ${record.name}", "Undo", 4500) {
                    app.perform { deps.library.saveChannel(channel, record.autoDownload) }
                }
            }
        }
    }

    fun setAutoAdd(enabled: Boolean) {
        val id = details?.channel?.id ?: return
        if (savedChannels.value?.any { it.id == id } != true) return
        app.perform { deps.library.setChannelAutoDownload(id, enabled) }
    }

    fun startSelecting(initial: String? = null) {
        if (videos.isEmpty()) return
        selecting = true
        if (initial != null && addable.any { it.id == initial }) selection = selection + initial
    }

    fun stopSelecting() {
        selecting = false
        selection = emptySet()
    }

    fun toggle(id: String) {
        if (addable.none { it.id == id }) return
        selection = if (id in selection) selection - id else selection + id
    }

    fun toggleAll() {
        selection = if (selection.size == addable.size) emptySet() else addable.mapTo(HashSet()) { it.id }
    }

    fun addSelected() {
        app.addAll(videos.filter { it.id in selection })
        stopSelecting()
    }
}

private fun VideoItem.isKind(kind: UploadKind) = when (kind) {
    UploadKind.ALL -> true
    UploadKind.VIDEOS -> !XId.isLivestream(id)
    UploadKind.LIVESTREAMS -> XId.isLivestream(id)
}
