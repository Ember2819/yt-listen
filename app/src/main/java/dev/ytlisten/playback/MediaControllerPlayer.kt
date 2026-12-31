package dev.ytlisten.playback

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.LibraryRepository
import dev.ytlisten.core.PlayerController
import dev.ytlisten.core.PlayerState
import dev.ytlisten.core.RepeatMode
import dev.ytlisten.core.Track
import dev.ytlisten.core.behindLiveMs
import dev.ytlisten.core.sameQueueAs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * [PlayerController] backed by a Media3 [MediaController] connected to [PlaybackService].
 * Connects lazily; commands issued before the connection completes are queued and replayed in order.
 * All methods may be called from any thread (they hop to the main thread).
 */
class MediaControllerPlayer(context: Context, private val library: LibraryRepository) : PlayerController {
    private val app = context.applicationContext
    private val scope = MainScope()
    private val main = Handler(Looper.getMainLooper())

    private val _state = MutableStateFlow(PlayerState())
    override val state: StateFlow<PlayerState> = _state.asStateFlow()

    private var controller: MediaController? = null
    private var connectJob: Job? = null
    private var tickerJob: Job? = null
    private val pending = ArrayList<(MediaController) -> Unit>()

    private val queueSelection = MutableStateFlow(QueueTrackSelection(emptySet()))
    private var librarySnapshot: QueueLibrarySnapshot? = null
    private val trackHints = QueueTrackHints()

    /** The queue as last published. Rebuilding it costs a lookup per item, so it's kept until something in it changes. */
    private var queue: List<Track> = emptyList()
    private var occurrences: List<Long> = emptyList()
    private var queueTimeline: Timeline? = null
    private var queueItems: List<MediaItem> = emptyList()
    private var queueStale = true

    /** Whether anything is collecting [state]. With the app closed nothing is, and the position needn't be polled. */
    private var watched = false

    init {
        scope.launch {
            _state.subscriptionCount.map { it > 0 }.distinctUntilChanged().collect {
                watched = it
                if (it) publish() // the position moved on while no one was looking
                updateTicker()
            }
        }
        scope.launch {
            observeQueueLibrary(queueSelection, library::tracksByIds).flowOn(Dispatchers.Default).collect { snapshot ->
                // A buffered result can reach main after the selection has changed.
                if (snapshot.selection !== queueSelection.value) return@collect
                librarySnapshot = snapshot
                queueStale = true
                publish()
            }
        }
        main.post { connect() }
    }

    // ---- connection ----

    @OptIn(UnstableApi::class)
    private fun connect() {
        if (controller?.isConnected == true || connectJob?.isActive == true) return
        connectJob = scope.launch {
            var attempt = 0
            while (isActive) {
                try {
                    val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
                    val c = MediaController.Builder(app, token).setListener(controllerListener).buildAsync().await()
                    controller = c
                    c.addListener(playerListener)
                    publish()
                    updateTicker()
                    val queued = pending.toList()
                    pending.clear()
                    queued.forEach { cmd -> runCatching { cmd(c) }.onFailure { Log.w(TAG, "Queued command failed", it) } }
                    return@launch
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    attempt++
                    Log.w(TAG, "MediaController connection failed (attempt $attempt)", e)
                    if (attempt >= 5) return@launch
                    delay(500L * attempt)
                }
            }
        }
    }

    private val controllerListener = object : MediaController.Listener {
        override fun onDisconnected(controller: MediaController) {
            if (this@MediaControllerPlayer.controller === controller) {
                this@MediaControllerPlayer.controller = null
                controller.removeListener(playerListener)
                queueTimeline = null
                queueItems = emptyList()
                updateLibrarySelection(emptySet())
                _state.value = _state.value.copy(isPlaying = false, isBuffering = false, queueRevision = -1)
                tickerJob?.cancel()
            }
        }

        override fun onExtrasChanged(controller: MediaController, extras: Bundle) = publish()
    }

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            publish()
            if (events.contains(Player.EVENT_IS_PLAYING_CHANGED)) updateTicker()
        }
    }

    /** Runs [block] on the main thread, optionally deferring it until the controller connects. */
    private fun exec(deferUntilConnected: Boolean = true, block: (MediaController) -> Unit) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { exec(deferUntilConnected, block) }
            return
        }
        val c = controller
        if (c != null && c.isConnected) {
            try { block(c) } catch (e: Throwable) { Log.w(TAG, "Player command failed", e) }
        } else if (deferUntilConnected) {
            pending += block
            connect()
        }
    }

    // ---- state ----

    private fun updateLibrarySelection(ids: Set<String>) {
        if (queueSelection.value.ids == ids) return
        // Existing entries keep their last published edits while the new set of IDs loads.
        if (ids.isEmpty()) librarySnapshot = null
        queueSelection.value = QueueTrackSelection(ids)
        trackHints.retainQueue(ids)
    }

    private fun trackFor(item: MediaItem): Track {
        val snapshot = librarySnapshot
        val id = item.mediaId
        snapshot?.tracks?.get(id)?.let { return it }
        val hint = trackHints[id]
        val stream = item.isQueuedStream
        val awaitingLibrary = snapshot?.selection?.ids?.contains(id) != true
        // Command hints fill in saved metadata while the first library result for the ID is pending.
        if (item.queueOccurrence == 0L || (!stream && awaitingLibrary)) {
            hint?.let { return it }
        }
        val md = item.mediaMetadata
        return Track(
            id = id,
            title = md.title?.toString() ?: "",
            channelName = md.artist?.toString() ?: "",
            channelId = hint?.channelId?.takeIf { stream },
            durationSec = (md.durationMs ?: 0L) / 1000,
            thumbnailUrl = md.artworkUri?.toString() ?: hint?.thumbnailUrl?.takeIf { stream },
            addedAt = 0,
            // Media3 can retain the original download flag long after the row is removed.
            downloadState = if (!stream && awaitingLibrary && md.extras?.getBoolean(MediaItems.EXTRA_DOWNLOADED) == true) {
                DownloadState.DONE
            } else DownloadState.STREAMING,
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
    }

    private fun queueOf(c: MediaController): List<Track> {
        val timeline = c.currentTimeline
        if (timeline !== queueTimeline) {
            queueItems = List(c.mediaItemCount) { c.getMediaItemAt(it) }
            occurrences = queueItems.map { it.queueOccurrence }
            val ids = queueItems.mapTo(HashSet()) { it.mediaId }
            updateLibrarySelection(ids)
            queueTimeline = timeline
            queueStale = true
        }
        if (queueStale) {
            queueStale = false
            val fresh = queueItems.map(::trackFor)
            if (fresh != queue) queue = fresh
        }
        return queue
    }

    private fun publish() {
        val c = controller ?: return
        if (!c.isConnected) return
        val queue = queueOf(c)
        val index = if (queue.isEmpty()) -1 else c.currentMediaItemIndex.coerceIn(0, queue.size - 1)
        val current = queue.getOrNull(index)
        val extras = c.sessionExtras
        val sleepAt = extras.getLong(Commands.EXTRA_SLEEP_ENDS_AT, 0L).takeIf { it > System.currentTimeMillis() }
        val duration = c.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: ((current?.durationSec ?: 0L).coerceAtLeast(0) * 1000)
        _state.value = PlayerState(
            current = current,
            queue = queue,
            currentIndex = index,
            queueRevision = extras.getLong(Commands.EXTRA_QUEUE_REVISION, -1L),
            queueOccurrences = occurrences,
            isPlaying = c.isPlaying,
            isBuffering = c.playbackState == Player.STATE_BUFFERING && c.playWhenReady,
            positionMs = c.currentPosition.coerceAtLeast(0),
            durationMs = duration,
            bufferedMs = c.bufferedPosition.coerceAtLeast(0),
            shuffle = c.shuffleModeEnabled,
            repeat = when (c.repeatMode) { Player.REPEAT_MODE_ALL -> RepeatMode.ALL; Player.REPEAT_MODE_ONE -> RepeatMode.ONE; else -> RepeatMode.OFF },
            speed = c.playbackParameters.speed,
            sleepTimerEndsAt = sleepAt,
            sleepAtEndOfTrack = extras.getBoolean(Commands.EXTRA_SLEEP_END_OF_TRACK, false),
            isLive = c.isCurrentMediaItemLive,
        )
    }

    private fun updateTicker() {
        val c = controller
        if (c != null && c.isPlaying && watched) {
            if (tickerJob?.isActive == true) return
            tickerJob = scope.launch {
                while (isActive) {
                    delay(250)
                    val cc = controller ?: break
                    if (!cc.isConnected) break
                    val s = _state.value
                    val sleepAt = s.sleepTimerEndsAt?.takeIf { it > System.currentTimeMillis() }
                    _state.value = s.copy(
                        positionMs = cc.currentPosition.coerceAtLeast(0),
                        bufferedMs = cc.bufferedPosition.coerceAtLeast(0),
                        durationMs = cc.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: s.durationMs,
                        sleepTimerEndsAt = sleepAt,
                    )
                }
            }
        } else {
            tickerJob?.cancel()
            tickerJob = null
        }
    }

    // ---- commands ----

    private fun execWithTracks(tracks: List<Track>, block: (MediaController) -> Unit) = exec { c ->
        val previousSelection = queueSelection.value
        trackHints.remember(tracks)
        try {
            block(c)
        } finally {
            // Keep the whole batch available until Media3 has installed its optimistic timeline.
            if (c.currentTimeline !== queueTimeline) publish()
            if (queueSelection.value === previousSelection) trackHints.retainQueue(previousSelection.ids)
        }
    }

    override fun playQueue(tracks: List<Track>, startIndex: Int, shuffle: Boolean) {
        if (tracks.isEmpty()) return
        val submitted = tracks.toList()
        // The caller already chose the first track, including when shuffle picked index zero.
        val start = startIndex.coerceIn(submitted.indices)
        val items = submitted.map(MediaItems::forController)
        execWithTracks(submitted) { c ->
            c.setMediaItems(items, start, C.TIME_UNSET)
            c.shuffleModeEnabled = shuffle
            c.prepare()
            c.play()
        }
    }

    override fun playPause() = exec { c ->
        // playWhenReady (not isPlaying) so tapping pause while buffering actually pauses.
        if (c.playWhenReady && c.playbackState != Player.STATE_ENDED && c.playbackState != Player.STATE_IDLE) {
            c.pause()
        } else {
            if (c.mediaItemCount == 0) return@exec
            if (c.playbackState == Player.STATE_IDLE) c.prepare()
            if (c.playbackState == Player.STATE_ENDED) c.seekToDefaultPosition(0)
            c.play()
        }
    }

    override fun next() = exec { it.seekToNext() }
    override fun previous() = exec { it.seekToPrevious() }
    override fun seekTo(positionMs: Long) = exec {
        // The last seconds of a livestream aren't there to play yet.
        if (it.isCurrentMediaItemLive && it.duration != C.TIME_UNSET && behindLiveMs(positionMs, it.duration) == 0L) {
            it.seekToDefaultPosition()
            return@exec publish()
        }
        // Naming the item makes this work before it has loaded too (a restored queue, say), when a plain seek is ignored.
        it.seekTo(it.currentMediaItemIndex, positionMs.coerceAtLeast(0))
        publish()
    }

    override fun seekToLive() = exec {
        it.seekToDefaultPosition()
        publish()
    }

    override fun skipToQueueIndex(index: Int) = exec { c ->
        if (index !in 0 until c.mediaItemCount) return@exec
        c.seekToDefaultPosition(index)
        if (c.playbackState == Player.STATE_IDLE) c.prepare()
        c.play()
    }

    override fun playNext(track: Track) = enqueue(listOf(track), playNext = true)

    override fun addToQueue(tracks: List<Track>) = enqueue(tracks, playNext = false)

    private fun enqueue(tracks: List<Track>, playNext: Boolean) {
        if (tracks.isEmpty()) return
        val submitted = tracks.toList()
        val items = submitted.mapTo(ArrayList(submitted.size), MediaItems::forController)
        // Only the service can know whether a paused queue is still being restored.
        items[0] = items[0].withQueueRequest(playNext)
        execWithTracks(submitted) { it.addMediaItems(items) }
    }

    override fun removeFromQueue(index: Int, expected: PlayerState) =
        editQueue(Commands.REMOVE_FROM_QUEUE, expected, from = index)

    override fun clearUpNext(expected: PlayerState) = editQueue(Commands.CLEAR_UP_NEXT, expected)

    override fun moveInQueue(from: Int, to: Int, expected: PlayerState) =
        editQueue(Commands.MOVE_IN_QUEUE, expected, from, to)

    // An edit made against a disconnected controller must never run on a future connection.
    private fun editQueue(action: String, expected: PlayerState, from: Int = -1, to: Int = -1) =
        exec(deferUntilConnected = false) { c ->
            if (!c.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS) || !expected.sameQueueAs(_state.value)) return@exec
            if (expected.queueRevision < 0 || expected.queueOccurrences.size != expected.queue.size) return@exec
            val signature = queueSignature(expected.queue.size, expected.queueOccurrences::get) ?: return@exec
            c.sendCustomCommand(SessionCommand(action, Bundle.EMPTY), Bundle().apply {
                putInt(Commands.ARG_INDEX, expected.currentIndex)
                putLong(Commands.EXTRA_QUEUE_REVISION, expected.queueRevision)
                putByteArray(Commands.ARG_OCCURRENCES, signature)
                putInt(Commands.ARG_FROM, from)
                putInt(Commands.ARG_TO, to)
            })
        }

    override fun setShuffle(enabled: Boolean) = exec { it.shuffleModeEnabled = enabled }

    override fun setRepeat(mode: RepeatMode) = exec {
        it.repeatMode = when (mode) {
            RepeatMode.OFF -> Player.REPEAT_MODE_OFF
            RepeatMode.ALL -> Player.REPEAT_MODE_ALL
            RepeatMode.ONE -> Player.REPEAT_MODE_ONE
        }
    }

    override fun setSpeed(speed: Float) = exec { it.setPlaybackSpeed(speed.coerceIn(0.25f, 3f)) }

    override fun setSleepTimer(minutes: Int) = exec { c ->
        c.sendCustomCommand(SessionCommand(Commands.SET_SLEEP_TIMER, Bundle.EMPTY), Bundle().apply { putInt(Commands.ARG_MINUTES, minutes) })
    }

    override fun setSleepAtEndOfTrack(enabled: Boolean) = exec(deferUntilConnected = !enabled) { c ->
        val args = Bundle().apply {
            putBoolean(Commands.ARG_ENABLED, enabled)
            if (enabled) {
                val target = c.currentMediaItem?.queueOccurrence?.takeIf { it != 0L } ?: return@exec
                putLong(Commands.ARG_OCCURRENCE, target)
            }
        }
        c.sendCustomCommand(SessionCommand(Commands.SET_SLEEP_END_OF_TRACK, Bundle.EMPTY), args)
    }

    companion object {
        private const val TAG = "PlayerController"
    }
}
