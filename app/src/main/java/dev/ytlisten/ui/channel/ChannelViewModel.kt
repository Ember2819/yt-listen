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

/** Which of an account's items to list. Only accounts on X mix videos and livestreams in one place. */
enum class UploadKind(val label: String) { ALL("All"), VIDEOS("Videos"), LIVESTREAMS("Livestreams") }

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
    var videos by mutableStateOf<List<VideoItem>>(emptyList())
        private set
    var kind by mutableStateOf(UploadKind.ALL)
        private set
    /** The loaded [videos] of the chosen [kind]. */
    val shown by derivedStateOf { videos.filter { it.isKind(kind) } }
    private var barrenPages = 0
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

    private var loadJob: Job? = null
    private var moreJob: Job? = null
    private val consumedPages = mutableSetOf<Any>()

    /** Null until saved-channel membership has loaded. */
    val savedChannels: StateFlow<List<SavedChannel>?> = deps.library.channels()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000, replayExpirationMillis = 0), null)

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
                    consumedPages.clear()
                    videos = it.videos.items.distinctBy { video -> video.id }
                    nextPage = it.videos.nextPage
                    moreError = null
                    pagingPaused = false
                    barrenPages = 0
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
        if (retry) barrenPages = 0
        val current = videos
        moreJob = viewModelScope.launch {
            loadNextPages(
                current, token, consumedPages, VideoItem::id,
                fetch = { deps.search.channelVideos(id, it) },
            ) { page, keepLoading, paused ->
                val before = shown.size
                videos = page.items
                nextPage = page.nextPage
                moreError = null
                barrenPages = if (shown.size > before) 0 else barrenPages + 1
                pagingPaused = paused || (!keepLoading && page.nextPage != null && barrenPages >= MAX_BARREN_PAGES)
                loadingMore = keepLoading
            }.onFailure {
                moreError = friendlyError(it)
                pagingPaused = false
                loadingMore = false
            }
        }
    }

    fun selectKind(value: UploadKind) {
        if (value == kind) return
        kind = value
        barrenPages = 0
        pagingPaused = false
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
        selection = if (selection.size == shown.size) emptySet() else shown.mapTo(HashSet()) { it.id }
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
