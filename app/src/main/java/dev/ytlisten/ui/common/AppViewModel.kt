package dev.ytlisten.ui.common

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ytlisten.core.ChannelItem
import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.MusicLinkKind
import dev.ytlisten.core.MusicLinkMatches
import dev.ytlisten.core.MusicService
import dev.ytlisten.core.NavidromeId
import dev.ytlisten.core.PlayerState
import dev.ytlisten.core.QueuePlaylistEntry
import dev.ytlisten.core.SearchItem
import dev.ytlisten.core.Track
import dev.ytlisten.core.VideoItem
import dev.ytlisten.core.isLiveStream
import dev.ytlisten.core.canSaveQueue
import dev.ytlisten.core.sameQueueIds
import dev.ytlisten.core.sourceUrl
import dev.ytlisten.extract.MusicLinkException
import dev.ytlisten.extract.MusicLinks
import dev.ytlisten.extract.PlaylistUnavailableException
import dev.ytlisten.extract.XLinks
import dev.ytlisten.extract.YouTubeLinks
import dev.ytlisten.ui.components.ToastState
import dev.ytlisten.ui.server.serverStatus
import dev.ytlisten.ui.settings.LibraryTransfer
import dev.ytlisten.ui.theme.Wallpaper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

data class UiMessage(
    val text: String,
    val durationMs: Long = 2800,
    val action: UiMessageAction? = null,
)

sealed interface UiMessageAction {
    val label: String

    class Callback(override val label: String, val onAction: (() -> Unit)?) : UiMessageAction

    data object OpenQueue : UiMessageAction {
        override val label = "View queue"
    }
}

sealed interface LinkState {
    data object Idle : LinkState
    data class Resolving(val text: String) : LinkState
    data class VideoOrPlaylist(val videoId: String, val playlistId: String) : LinkState
    /** [note] says where the item came from when that isn't obvious (a Spotify, SoundCloud or Pandora song matched on YouTube). */
    data class Found(val item: SearchItem, val note: String? = null) : LinkState
    /** Several videos shared together (a playlist or a batch of tracks), in order. */
    data class FoundCollection(
        val name: String?,
        val items: List<VideoItem>,
        val note: String? = null,
        val youtubePlaylist: Boolean = false,
    ) : LinkState
    data class Failed(val text: String, val message: String, val canRetry: Boolean) : LinkState
}

private const val UNDO_WINDOW_MS = 5000L
private const val STILL_LIVE_MESSAGE = "Still live. You can save it once the stream has ended."
private const val OFFLINE_PLAYBACK_MESSAGE = "Connect to the internet to stream these tracks."

/** A not-yet-saved video, shaped as a Track so the player can stream it. */
fun VideoItem.asStreamTrack(): Track = Track(
    id = id,
    title = title,
    channelName = channelName,
    channelId = channelId,
    durationSec = durationSec,
    thumbnailUrl = thumbnailUrl,
    addedAt = 0,
    downloadState = DownloadState.STREAMING,
    progress = 0f,
    localPath = null,
    fileSizeBytes = 0,
    errorMessage = null,
    lastPlayedAt = null,
    playCount = 0,
    lastPositionMs = 0,
    favorite = false,
    sourceUsed = null,
)

fun Track.asVideo(): VideoItem = VideoItem(
    id = id,
    title = title,
    channelName = channelName,
    channelId = channelId,
    durationSec = durationSec,
    thumbnailUrl = thumbnailUrl,
    isLive = isLiveStream,
)

private fun Track.asQueuePlaylistItem(): VideoItem {
    val artwork = thumbnailUrl?.toHttpUrlOrNull()?.takeUnless { url ->
        // Subsonic cover URLs carry a username plus a token or password.
        NavidromeId.isSong(id) || url.username.isNotEmpty() || url.password.isNotEmpty() ||
            ("u" in url.queryParameterNames && ("t" in url.queryParameterNames || "p" in url.queryParameterNames))
    }
    return asVideo().copy(thumbnailUrl = artwork?.toString())
}

internal class QueuePlaylistDraft(val displayed: PlayerState) {
    // A track can disappear from the library while its queue occurrence remains playable.
    val removedIds = mutableSetOf<String>()
    var saving = false

    private val confirmed = displayed.canSaveQueue()

    fun matches(state: PlayerState): Boolean = confirmed &&
        displayed.queueRevision == state.queueRevision && displayed.queueOccurrences == state.queueOccurrences &&
        displayed.queue.sameQueueIds(state.queue)
}

val Track.url: String get() = sourceUrl(id)

/**
 * App-wide actions and transient state: snackbars, undoable removals, shared links and the
 * moment at which to ask for the notification permission. Outlives individual screens.
 */
class AppViewModel internal constructor(
    private val deps: UiDeps,
    private val offlineAudioDispatcher: CoroutineDispatcher,
) : ViewModel() {
    constructor(deps: UiDeps) : this(deps, Dispatchers.IO)

    val wallpaper = Wallpaper()
    val serverStatus = deps.serverStatus(viewModelScope)
    private val library = deps.library
    private val player = deps.player
    internal val backup = LibraryTransfer(library, viewModelScope)

    private val messageChannel = Channel<UiMessage>(Channel.BUFFERED)
    internal val toasts = ToastState()

    init {
        viewModelScope.launch {
            // Keep the active toast and its original deadline across configuration changes.
            messageChannel.receiveAsFlow().collectLatest { message ->
                val toast = toasts.show(message)
                delay(message.durationMs)
                toasts.dismiss(toast)
            }
        }
    }

    fun message(text: String, actionLabel: String? = null, durationMs: Long = 2800, onAction: (() -> Unit)? = null) {
        messageChannel.trySend(UiMessage(text, durationMs, actionLabel?.let { UiMessageAction.Callback(it, onAction) }))
    }

    /** Runs an engine call that outlives the screen that asked for it, reporting failures. */
    fun perform(failure: String = "That didn't work", block: suspend CoroutineScope.() -> Unit): Job =
        viewModelScope.launch {
            attempt { block() }.onFailure { message(failure) }
        }

    // region Removal with undo ---------------------------------------------------------------

    private val hiddenIds = MutableStateFlow<Set<String>>(emptySet())

    /** Tracks awaiting deletion; lists must filter these out. */
    val hidden: StateFlow<Set<String>> = hiddenIds.asStateFlow()
    private val pending = mutableMapOf<String, Job>()
    // Keep a playlist save and removal commit in order even when either repository call suspends.
    private val queuePlaylistEdits = Mutex()
    private val queuePlaylistDrafts = mutableSetOf<QueuePlaylistDraft>()

    /** Hides immediately and deletes (with the audio file) once the undo window has passed. */
    fun removeTracks(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        val ids = tracks.map { it.id }.toSet()
        hiddenIds.update { it + ids }
        val job = viewModelScope.launch {
            delay(UNDO_WINDOW_MS)
            ids.forEach { id ->
                queuePlaylistEdits.withLock {
                    // Saving an imported playlist may have restored just one track from a selection.
                    if (pending[id] != coroutineContext.job) return@withLock
                    pending.remove(id)
                    attempt { library.removeTrack(id) }
                        .onSuccess {
                            pendingPlaybackRemovals?.add(id)
                            pendingQueueAdditions.forEach { it.removedIds += id }
                            queuePlaylistDrafts.forEach { it.removedIds += id }
                        }
                        .onFailure { message("Couldn't remove a track") }
                }
            }
            hiddenIds.update { it - ids.filterNot(pending::containsKey).toSet() }
        }
        ids.forEach { pending[it] = job }
        val label = if (tracks.size == 1) "Removed from library" else "Removed ${tracks.size} tracks"
        message(label, "Undo", UNDO_WINDOW_MS - 200) { restore(ids) }
    }

    private fun restore(ids: Set<String>) {
        ids.forEach { pending.remove(it) }
        hiddenIds.update { it - ids }
    }

    // endregion
    // region Library -------------------------------------------------------------------------

    /** Ids of the saved tracks, shared by every row that shows whether its video is saved. */
    val savedIds: StateFlow<Set<String>> = library.trackIds()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    private val notificationWish = MutableStateFlow(false)

    /** Becomes true the first time the user does something that benefits from notifications. */
    val wantsNotifications: StateFlow<Boolean> = notificationWish.asStateFlow()

    internal fun requestNotifications() {
        notificationWish.value = true
    }

    fun notificationsHandled() {
        notificationWish.value = false
    }

    fun download(track: Track) {
        requestNotifications()
        perform("Couldn’t start the download") { library.retryDownload(track.id) }
    }

    fun add(video: VideoItem) {
        if (video.isLive) return message(STILL_LIVE_MESSAGE, durationMs = 4000)
        requestNotifications()
        if (video.id in hiddenIds.value) {
            restore(setOf(video.id))
            return
        }
        perform("Couldn't add that video") {
            val saved = library.isInLibrary(video.id).first()
            library.addVideo(video)
            // Undo removes the track and its audio, so only offer it for one that wasn't there before.
            if (saved) message("Already in your library")
            else message("Added to library", "Undo", 4000) {
                perform { library.removeTrack(video.id) }
            }
        }
    }

    fun addAll(all: List<VideoItem>) {
        val videos = all.filterNot { it.isLive }
        if (videos.isEmpty()) return if (all.isEmpty()) Unit else message(STILL_LIVE_MESSAGE, durationMs = 4000)
        requestNotifications()
        perform("Couldn't add those videos") {
            restore(videos.map { it.id }.toSet().intersect(hiddenIds.value))
            library.addVideos(videos)
            message("Added ${plural(videos.size, "video")} to library")
        }
    }

    fun saveChannel(channel: ChannelItem) {
        perform("Couldn't save the channel") {
            library.saveChannel(channel)
            message("Saved ${channel.name}")
        }
    }

    internal fun draftQueuePlaylist(displayed: PlayerState): QueuePlaylistDraft =
        QueuePlaylistDraft(displayed).also { queuePlaylistDrafts.add(it) }

    internal fun dismissQueuePlaylist(draft: QueuePlaylistDraft) {
        if (!draft.saving) queuePlaylistDrafts.remove(draft)
    }

    internal fun saveQueueAsPlaylist(draft: QueuePlaylistDraft, name: String) {
        if (name.isBlank() || draft.saving || draft !in queuePlaylistDrafts) return
        draft.saving = true
        perform("Couldn't save that playlist") {
            try {
                if (!draft.matches(player.state.value)) {
                    message("Queue changed. Open the save dialog again.")
                    return@perform
                }
                // Parsing and checking artwork URLs for a large queue must not block the UI.
                val entries = withContext(offlineAudioDispatcher) {
                    draft.displayed.queue.mapIndexed { index, track ->
                        QueuePlaylistEntry(draft.displayed.queueOccurrences[index], track.asQueuePlaylistItem())
                    }
                }
                queuePlaylistEdits.withLock {
                    if (!draft.matches(player.state.value)) {
                        message("Queue changed. Open the save dialog again.")
                        return@withLock
                    }
                    val excluded = hiddenIds.value + draft.removedIds
                    val items = if (excluded.isEmpty()) entries else entries.filterNot { it.video.id in excluded }
                    val saved = library.saveQueuePlaylist(name.trim(), items)
                    message(if (saved == null) "No tracks to save from the queue" else "Playlist saved")
                }
            } finally {
                queuePlaylistDrafts.remove(draft)
            }
        }
    }

    // endregion
    // region Playback ------------------------------------------------------------------------

    private var pendingPlayback: Job? = null
    private var pendingPlaybackRemovals: MutableSet<String>? = null
    private var playbackGeneration = 0L
    private var queueAdditionJobs: Job? = null
    private val pendingQueueAdditions = ArrayDeque<QueueAddition>()

    private class QueueAddition {
        val turn = CompletableDeferred<Unit>()
        // A pending addition can outlast the undo window, when the ID leaves hiddenIds.
        val removedIds = mutableSetOf<String>()
    }

    private fun supersedePlayback() {
        playbackGeneration++
        val oldPlayback = pendingPlayback
        val oldAdditions = queueAdditionJobs
        pendingPlayback = null
        pendingPlaybackRemovals = null
        queueAdditionJobs = null
        pendingQueueAdditions.clear()
        oldPlayback?.cancel()
        oldAdditions?.cancel()
    }

    private fun launchPlayback(failure: String, block: suspend CoroutineScope.(Set<String>) -> Unit): Job {
        // An item can leave hiddenIds while its file or library lookup is still pending.
        val removedIds = mutableSetOf<String>()
        pendingPlaybackRemovals = removedIds
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                attempt { block(removedIds) }.onFailure {
                    ensureActive()
                    message(failure)
                }
            } finally {
                if (pendingPlaybackRemovals === removedIds) pendingPlaybackRemovals = null
            }
        }
        pendingPlayback = job
        job.start()
        return job
    }

    fun play(tracks: List<Track>, index: Int = 0, shuffle: Boolean = false) {
        if (tracks.isEmpty()) return
        supersedePlayback()
        startPlayback(tracks, index, shuffle)
    }

    private fun startPlayback(tracks: List<Track>, index: Int = 0, shuffle: Boolean = false) {
        requestNotifications()
        val start = if (shuffle) tracks.indices.random() else index.coerceIn(tracks.indices)
        player.playQueue(tracks, start, shuffle)
    }

    /** Every track can stream, including one whose download is paused or still in progress. */
    fun playAll(tracks: List<Track>, shuffle: Boolean = false) = playAvailable(tracks, null, shuffle)

    internal fun playAvailable(tracks: List<Track>, selectedId: String?, shuffle: Boolean, resumeAtMs: Long = 0) {
        val visible = visibleTracks(tracks)
        if (visible.isEmpty() || (selectedId != null && visible.none { it.id == selectedId })) return

        supersedePlayback()
        if (deps.hasNetwork()) {
            startAvailablePlayback(visible, selectedId, shuffle, resumeAtMs)
            return
        }

        launchPlayback("Couldn't check downloaded tracks") { removedIds ->
            val available = offlineTracks(visible)
            ensureActive()
            if (selectedId == null || (selectedId !in hiddenIds.value && selectedId !in removedIds)) {
                startAvailablePlayback(visibleTracks(available, removedIds), selectedId, shuffle, resumeAtMs)
            }
        }
    }

    private suspend fun offlineTracks(tracks: List<Track>): List<Track> = withContext(offlineAudioDispatcher) {
        val context = currentCoroutineContext()
        tracks.filter { track ->
            context.ensureActive()
            library.hasOfflineAudio(track)
        }
    }

    private fun visibleTracks(tracks: List<Track>, removedIds: Set<String> = emptySet()): List<Track> {
        val hidden = hiddenIds.value
        if (hidden.isEmpty() && removedIds.isEmpty()) return tracks
        return tracks.filterNot { it.id in hidden || it.id in removedIds }
    }

    private fun startAvailablePlayback(tracks: List<Track>, selectedId: String?, shuffle: Boolean, resumeAtMs: Long = 0) {
        val index = if (selectedId == null) 0 else tracks.indexOfFirst { it.id == selectedId }
        if (tracks.isEmpty() || index < 0) message(OFFLINE_PLAYBACK_MESSAGE)
        else {
            startPlayback(tracks, index, shuffle)
            if (resumeAtMs > 0) player.seekTo(resumeAtMs)
        }
    }

    /** Plays a track and returns to where the listener left off. */
    fun resume(track: Track) {
        playAvailable(listOf(track), track.id, shuffle = false, resumeAtMs = track.lastPositionMs)
    }

    private suspend fun trackFor(video: VideoItem): Track =
        library.track(video.id).first() ?: video.asStreamTrack()

    fun playNow(video: VideoItem): Job {
        supersedePlayback()
        return launchPlayback("Couldn't play that video") { removedIds ->
            val tracks = listOf(trackFor(video))
            val playable = if (deps.hasNetwork()) tracks else offlineTracks(tracks)
            ensureActive()
            if (video.id !in hiddenIds.value && video.id !in removedIds) {
                startAvailablePlayback(playable, video.id, shuffle = false)
            }
        }
    }

    fun playNext(video: VideoItem) = queueTrack(playNext = true) { trackFor(video) }

    fun enqueue(video: VideoItem) = queueTrack(playNext = false) { trackFor(video) }

    fun playNextTrack(track: Track) {
        queueTrack(playNext = true) { track }
    }

    fun enqueueTrack(track: Track) {
        queueTrack(playNext = false) { track }
    }

    /** Resolves playlist tracks in saved order and appends the playable ones as a single batch. */
    fun enqueuePlaylist(loadTracks: suspend () -> List<Track>) {
        queueAddition("Couldn't add the playlist to the queue", resolve = {
            val visible = visibleTracks(loadTracks())
            when {
                visible.isEmpty() -> null
                deps.hasNetwork() -> visible
                else -> offlineTracks(visible)
            }
        }) { playable ->
            if (playable == null) return@queueAddition
            if (playable.isEmpty()) {
                message(OFFLINE_PLAYBACK_MESSAGE)
                return@queueAddition
            }
            val available = visibleTracks(playable, removedIds)
            if (available.isEmpty()) return@queueAddition
            requestNotifications()
            player.addToQueue(available)
            confirmQueueAction("Added to queue")
        }
    }

    private fun queueTrack(playNext: Boolean, resolve: suspend () -> Track): Job = queueAddition(resolve = resolve) { track ->
        if (track.id in hiddenIds.value || track.id in removedIds) return@queueAddition
        requestNotifications()
        if (playNext) {
            player.playNext(track)
            confirmQueueAction("Playing next")
        } else {
            player.addToQueue(track)
            confirmQueueAction("Added to queue")
        }
    }

    private fun <T> queueAddition(
        failure: String = "That didn't work",
        resolve: suspend () -> T,
        commit: QueueAddition.(T) -> Unit,
    ): Job {
        val generation = playbackGeneration
        val earlierPlayback = pendingPlayback
        val jobs = queueAdditionJobs ?: SupervisorJob(viewModelScope.coroutineContext.job).also { queueAdditionJobs = it }
        val addition = QueueAddition()
        pendingQueueAdditions.addLast(addition)
        if (pendingQueueAdditions.size == 1) addition.turn.complete(Unit)

        // Start resolving immediately, then dispatch after earlier playback and queue taps.
        return viewModelScope.launch(jobs, start = CoroutineStart.UNDISPATCHED) {
            try {
                val resolved = attempt { resolve() }
                addition.turn.await()
                earlierPlayback?.join()
                ensureActive()
                if (generation == playbackGeneration) {
                    attempt { addition.commit(resolved.getOrThrow()) }.onFailure { message(failure) }
                }
            } finally {
                if (generation == playbackGeneration) {
                    val wasFirst = pendingQueueAdditions.firstOrNull() === addition
                    pendingQueueAdditions.remove(addition)
                    if (wasFirst) pendingQueueAdditions.firstOrNull()?.turn?.complete(Unit)
                }
            }
        }
    }

    private fun confirmQueueAction(text: String) {
        messageChannel.trySend(UiMessage(text, action = UiMessageAction.OpenQueue))
    }

    // endregion
    // region Shared and pasted links ---------------------------------------------------------

    private val link = MutableStateFlow<LinkState>(LinkState.Idle)
    val linkState: StateFlow<LinkState> = link.asStateFlow()
    private var linkJob: Job? = null

    fun openLink(text: String) {
        linkJob?.cancel()
        linkJob = viewModelScope.launch {
            val collection = YouTubeLinks.collection(text)
            val listId = if (collection == null) YouTubeLinks.playlistId(text)?.takeUnless {
                YouTubeLinks.isPersonalPlaylist(it) && YouTubeLinks.parse(text) is YouTubeLinks.Parsed.Video
            } else null
            if (listId != null) {
                val video = YouTubeLinks.parse(text) as? YouTubeLinks.Parsed.Video
                if (video == null) loadPlaylist(listId)
                else link.value = LinkState.VideoOrPlaylist(video.id, listId)
            } else if (collection == null && findYouTubeLink(text) == null && MusicLinks.find(text) != null) {
                openMusicLink(text)
            } else if (collection != null) {
                link.value = LinkState.Resolving(plural(collection.ids.size, "track"))
                attempt { deps.search.resolveVideos(collection.ids) }.fold(
                    onSuccess = { items ->
                        link.value = if (items.isNotEmpty()) LinkState.FoundCollection(collection.name, items)
                        else LinkState.Failed(text, "Those videos couldn't be loaded.", true)
                    },
                    onFailure = { link.value = LinkState.Failed(text, friendlyError(it), true) },
                )
            } else {
                val target = findYouTubeLink(text) ?: XLinks.find(text) ?: text.trim()
                link.value = LinkState.Resolving(target)
                attempt { deps.search.resolveLink(target) }.fold(
                    onSuccess = { item ->
                        link.value = if (item != null) LinkState.Found(item)
                        else LinkState.Failed(target, "That doesn't look like a YouTube or X link Listen can open.", false)
                    },
                    onFailure = { link.value = LinkState.Failed(target, friendlyError(it), true) },
                )
            }
        }
    }

    fun openPlaylistLink(id: String) = openLink("https://www.youtube.com/playlist?list=$id")

    private suspend fun loadPlaylist(id: String) {
        link.value = LinkState.Resolving("Loading YouTube playlist…")
        val job = currentCoroutineContext().job
        val result = attempt {
            deps.search.youtubePlaylist(id) { count ->
                link.update {
                    if (job.isActive && it is LinkState.Resolving) LinkState.Resolving("Loading playlist · ${plural(count, "track")}") else it
                }
            }
        }
        currentCoroutineContext().ensureActive()
        val url = "https://www.youtube.com/playlist?list=$id"
        link.value = result.fold(
            onSuccess = { playlist ->
                if (playlist.items.isEmpty()) {
                    LinkState.Failed(url, "This playlist is empty or has no available tracks.", true)
                } else {
                    val note = listOfNotNull(
                        "YouTube",
                        "${playlist.unavailable} unavailable".takeIf { playlist.unavailable > 0 },
                        "Only the first ${playlist.items.size} tracks loaded".takeIf { playlist.truncated },
                    ).joinToString(" · ")
                    LinkState.FoundCollection(playlist.name, playlist.items, note, youtubePlaylist = true)
                }
            },
            onFailure = {
                when (it) {
                    is PlaylistUnavailableException -> LinkState.Failed(url, "This playlist is private or unavailable. Try a public or unlisted link.", false)
                    is IllegalArgumentException -> LinkState.Failed(url, "Check the YouTube playlist link and try again.", false)
                    else -> LinkState.Failed(url, "Couldn’t load the playlist. Check your connection and try again.", true)
                }
            },
        )
    }

    /**
     * A Spotify, SoundCloud or Pandora link. SoundCloud tracks are offered as they are where SoundCloud streams them;
     * every other song is found on YouTube and offered from there.
     */
    private suspend fun openMusicLink(text: String) {
        val target = MusicLinks.find(text) ?: text.trim()
        link.value = LinkState.Resolving(target)
        val job = currentCoroutineContext().job
        val doing = if (MusicLinks.findWithService(text)?.first == MusicService.SOUNDCLOUD) "Loading songs" else "Finding songs on YouTube"
        attempt {
            deps.search.resolveMusicLink(text) { done, total ->
                // Progress arrives from worker threads; once this link is dismissed or replaced, it must not reopen the sheet.
                if (total > 1) link.update {
                    if (job.isActive && it is LinkState.Resolving) LinkState.Resolving("$doing \u00b7 $done of $total") else it
                }
            }
        }.fold(
            onSuccess = { found -> link.value = found?.let(::musicLinkState) ?: LinkState.Failed(target, "Listen can't open that link.", false) },
            onFailure = {
                link.value = if (it is MusicLinkException) LinkState.Failed(target, it.message.orEmpty(), false)
                else LinkState.Failed(target, friendlyError(it), true)
            },
        )
    }

    private fun musicLinkState(found: MusicLinkMatches): LinkState {
        val from = found.service.label
        return if (found.kind == MusicLinkKind.TRACK) {
            LinkState.Found(SearchItem.Video(found.items.first()), if (found.direct > 0) "From $from" else "Matched from $from")
        } else {
            val missing = found.total - found.items.size
            val matched = found.items.size - found.direct
            val note = when {
                found.direct > 0 && missing == 0 && matched == 0 -> "From $from"
                found.direct > 0 -> listOfNotNull(
                    "${found.direct} from $from",
                    "$matched matched on YouTube".takeIf { matched > 0 },
                    "$missing not found".takeIf { missing > 0 },
                ).joinToString(" \u00b7 ")
                missing > 0 -> "Found ${found.items.size} of ${found.total} $from songs on YouTube"
                else -> "Matched from $from"
            }
            LinkState.FoundCollection(found.name, found.items, note)
        }
    }

    fun dismissLink() {
        linkJob?.cancel()
        link.value = LinkState.Idle
    }

    /** Saves a shared collection of videos as a new playlist and reports its id. */
    fun saveCollection(name: String?, items: List<VideoItem>, download: Boolean, then: (Long) -> Unit) {
        if (items.isEmpty()) return
        if (download) requestNotifications()
        perform("Couldn't save that playlist") {
            restore(items.map { it.id }.toSet().intersect(hiddenIds.value))
            val id = library.savePlaylist(name?.trim().takeUnless { it.isNullOrEmpty() } ?: "Shared playlist", items, download)
            message("Playlist saved")
            then(id)
        }
    }

    // endregion

    /** Selection action bars currently docked above the mini player. */
    var dockedBars by mutableIntStateOf(0)
        private set

    /** Reports a docked bar; call the returned function when it leaves. */
    fun dockBar(): () -> Unit {
        dockedBars++
        return { dockedBars-- }
    }

    /** Which Library segment is showing; shared so other screens can deep-link into it. */
    val libraryTab = MutableStateFlow(0)

    /** Incremented to ask the Search screen to focus its field. */
    val searchFocus = MutableStateFlow(0)

    /** A tab index each time its nav button is tapped while its root is already showing. */
    val reselected = MutableSharedFlow<Int>(extraBufferCapacity = 1)
}
