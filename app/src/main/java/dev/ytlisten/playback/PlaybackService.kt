package dev.ytlisten.playback

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import android.media.audiofx.LoudnessEnhancer
import android.os.Bundle
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dev.ytlisten.ListenActivity
import dev.ytlisten.core.RepeatMode
import dev.ytlisten.data.Engine
import dev.ytlisten.data.ListeningClockSample
import dev.ytlisten.data.ListeningSession
import dev.ytlisten.data.PlaybackSnapshot
import dev.ytlisten.data.QueuedStream
import dev.ytlisten.data.restoredTracks
import dev.ytlisten.data.TrackEntity
import dev.ytlisten.extract.AllSourcesFailedException
import dev.ytlisten.extract.ErrorText
import dev.ytlisten.extract.Http
import dev.ytlisten.widget.PlaybackWidgetBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZonedDateTime

/**
 * Media3 library service hosting the ExoPlayer. Media3's default notification provides the native media
 * notification, lockscreen and quick-settings player; MediaLibraryService also exposes a browse tree for
 * Android Auto / Wear / Bluetooth browsers.
 */
@UnstableApi
class PlaybackService : MediaLibraryService() {

    private lateinit var engine: Engine
    private lateinit var exo: ExoPlayer
    private lateinit var player: ShufflingPlayer
    private lateinit var trackResolver: TrackResolver
    private var session: MediaLibrarySession? = null
    private val scope: CoroutineScope = MainScope()
    private var stopObservingServer: (() -> Unit)? = null
    private val playerReleased = CompletableDeferred<Unit>()

    private var loudness: LoudnessEnhancer? = null
    private var normalize = false

    private var sleepJob: Job? = null
    private var sleepEndsAt: Long? = null
    private var sleepOccurrence: Long? = null
    private val sleepAtEndOfTrack get() = sleepOccurrence != null
    private var queueRevision = 0L
    /** "Loop playlists": with repeat off, a finished queue starts over from its first track. */
    private var loopQueue = false

    private var countedCurrent = false
    private var errorRetries = 0
    private var consecutiveSkips = 0
    private var restoring: Job? = null
    private var applyingRestore = false
    private var pendingSave: Job? = null
    private var currentFavorite = false
    private var favoriteJob: Job? = null
    /** The volume to return to while the sleep timer is fading out. */
    private var fadingFrom: Float? = null
    private lateinit var live: LivePlayback
    private val bookmarks by lazy {
        val appEngine = engine
        PlaybackBookmarks(
            scope, appEngine.playbackSaves,
            readPosition = { id -> appEngine.library.getEntity(id)?.let(::resumePositionFor) ?: 0L },
            writePosition = { id, position -> appEngine.library.savePosition(id, position) },
        )
    }
    /** elapsedRealtime when playback last started, or 0 while it isn't running. */
    private var playingSince = 0L
    private val spectrum = SpectrumTap()
    private lateinit var haptics: HapticBass
    private var widgets: PlaybackWidgetBridge? = null
    private val listeningClockChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            flushListening()
        }
    }

    override fun onCreate() {
        super.onCreate()
        engine = Engine.get(this)
        trackResolver = TrackResolver(engine)

        // OkHttp for streaming; adds a default UA only when the resolved stream didn't specify one.
        val okHttp = Http.client.newBuilder()
            .callTimeout(0, java.util.concurrent.TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val req = chain.request()
                chain.proceed(if (req.header("User-Agent") == null) req.newBuilder().header("User-Agent", Http.BROWSER_UA).build() else req)
            }
            .build()
        val upstream = DefaultDataSource.Factory(this, OkHttpDataSource.Factory(okHttp))
        val dataSourceFactory = ResolvingDataSource.Factory(upstream, trackResolver)

        // Decoded audio passes through the spectrum tap on its way out, for the Now Playing visualizer, and
        // through haptic bass.
        haptics = HapticBass(this)
        val renderers = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
                DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessorChain(TappedProcessorChain(TeeAudioProcessor(AudioSinks(spectrum, haptics))))
                    .build()
        }
        exo = ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(TrackSourceFactory(DefaultMediaSourceFactory(dataSourceFactory), HlsMediaSource.Factory(upstream), trackResolver))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(30_000)
            .build()
        // Livestream replays from X carry the picture too. Nothing shows it, so it isn't worth decoding or buffering.
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
        player = ShufflingPlayer(exo) { it.queueOccurrence.takeIf { token -> token != 0L } }
        live = LivePlayback(exo, scope)
        exo.addListener(live)
        exo.addListener(listener)

        val sessionActivity = PendingIntent.getActivity(
            this, 0,
            Intent(this, ListenActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaLibrarySession.Builder(this, player, callback)
            .setSessionActivity(sessionActivity)
            .setMediaButtonPreferences(buttons())
            .build()
        setShowNotificationForIdlePlayer(SHOW_NOTIFICATION_FOR_IDLE_PLAYER_NEVER)
        // Home screen widget: follows the player from here, so it updates even with the app closed.
        widgets = PlaybackWidgetBridge(this, exo)

        observeSettings()
        val clockChanges = IntentFilter(Intent.ACTION_TIME_CHANGED).apply { addAction(Intent.ACTION_TIMEZONE_CHANGED) }
        ContextCompat.registerReceiver(this, listeningClockChanges, clockChanges, ContextCompat.RECEIVER_NOT_EXPORTED)
        restoreIfEmpty()
        startPeriodicSave()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        saveState()
        if (!isPlaybackOngoing) pauseAllPlayersAndStopSelf()
    }

    override fun onDestroy() {
        unregisterReceiver(listeningClockChanges)
        stopObservingServer?.invoke()
        saveState()
        widgets?.release()
        widgets = null
        sleepJob?.cancel()
        scope.cancel()
        releaseLoudness()
        session?.run {
            release()
            session = null
        }
        stopListening()
        exo.removeListener(listener)
        exo.removeListener(live)
        exo.release()
        playerReleased.complete(Unit)
        haptics.release()
        super.onDestroy()
    }

    // ---- settings: skip silence, volume normalisation, looping and haptic bass ----

    private fun closeRemoteSource(id: String) {
        // Keep the queue and position, so the listener can reconnect and resume.
        exo.pause()
        exo.stop()
        trackResolver.invalidate(id, rejected = false)
    }

    private fun discardStaleServerBuffers() {
        val current = exo.currentMediaItem
        if (current != null && trackResolver.hasStaleServerBuffer(current.serverSourceKey)) {
            closeRemoteSource(current.mediaId)
            return
        }
        val currentIndex = exo.currentMediaItemIndex
        for (index in 0 until exo.mediaItemCount) {
            if (index == currentIndex) continue
            val item = exo.getMediaItemAt(index)
            if (trackResolver.hasStaleServerBuffer(item.serverSourceKey)) {
                // Recreate this occurrence's source in place, keeping the playing source and its position.
                exo.replaceMediaItem(index, item.withFreshServerSource())
            }
        }
    }

    /** Flush buffered audio on Media3's playback thread before the new account becomes visible. */
    private suspend fun beforeServerChange() = withContext(Dispatchers.Main.immediate) {
        if (!scope.isActive) return@withContext
        discardStaleServerBuffers()
        // The application thread may already see an all-local queue while the renderer is still
        // processing a removal of the old server item. Wait for those earlier edits as well.
        val flushed = CompletableDeferred<Unit>()
        if (Handler(exo.playbackLooper).post { flushed.complete(Unit) }) {
            select<Unit> {
                flushed.onAwait { }
                playerReleased.onAwait { }
            }
        }
    }

    private fun observeSettings() {
        stopObservingServer = engine.navidromeStore.sessions.beforeChange(::beforeServerChange)
        scope.launch {
            engine.settings.settings.map { it.skipSilence to it.normalizeVolume }.distinctUntilChanged().collect { (skip, norm) ->
                exo.skipSilenceEnabled = skip
                normalize = norm
                applyLoudness()
            }
        }
        scope.launch {
            engine.settings.settings.map { it.loopQueue }.distinctUntilChanged().collect { loopQueue = it }
        }
        scope.launch {
            engine.settings.settings.map { it.hapticBass }.distinctUntilChanged().collect { haptics.enabled = it }
        }
    }

    private fun applyLoudness() {
        if (!normalize) { releaseLoudness(); return }
        val sid = exo.audioSessionId
        if (sid == C.AUDIO_SESSION_ID_UNSET) return
        try {
            if (loudness == null) loudness = LoudnessEnhancer(sid)
            loudness?.setTargetGain(NORMALIZE_GAIN_MB)
            loudness?.enabled = true
        } catch (e: Throwable) {
            Log.w(TAG, "LoudnessEnhancer unavailable: ${e.message}")
            releaseLoudness()
        }
    }

    private fun releaseLoudness() {
        runCatching { loudness?.release() }
        loudness = null
    }

    // ---- state persistence ----

    private class StoredQueue(
        val ids: List<String>,
        val streams: Map<String, QueuedStream>,
        val occurrences: LongArray,
    )
    private var storedQueue: StoredQueue? = null

    /** Capture the queue once per structural change, not on every seek and ten-second position save. */
    private fun queueForSave(): StoredQueue {
        storedQueue?.let { return it }
        val streams = mutableMapOf<String, QueuedStream>()
        val occurrences = LongArray(exo.mediaItemCount)
        val ids = List(exo.mediaItemCount) { index ->
            val item = exo.getMediaItemAt(index)
            occurrences[index] = item.queueOccurrence
            if (item.isQueuedStream) {
                val metadata = item.mediaMetadata
                streams[item.mediaId] = QueuedStream(
                    metadata.title?.toString().orEmpty().take(512),
                    metadata.artist?.toString().orEmpty().take(256),
                    metadata.durationMs?.div(1000) ?: -1,
                )
            }
            item.mediaId
        }
        return StoredQueue(ids, streams, occurrences).also { storedQueue = it }
    }

    private fun snapshot(ended: Boolean): PlaybackSnapshot {
        val queue = queueForSave()
        // A place in a livestream is only good for as long as it stays loaded.
        val position = if (exo.isCurrentMediaItemLive) 0 else exo.currentPosition
        val start = QueueStart.forSave(exo.currentMediaItemIndex, position, ended)
        return PlaybackSnapshot(
            queueIds = queue.ids,
            streams = queue.streams,
            index = start.index,
            positionMs = start.positionMs,
            shuffle = exo.shuffleModeEnabled,
            repeat = when (exo.repeatMode) { Player.REPEAT_MODE_ALL -> RepeatMode.ALL; Player.REPEAT_MODE_ONE -> RepeatMode.ONE; else -> RepeatMode.OFF },
            speed = exo.playbackParameters.speed,
            originalOrderIndices = if (queue.ids.isEmpty()) null else player.snapshotOriginalOrder(queueRevision),
        )
    }

    /** Persists queue/position and the current track's resume position. Uses the app scope so it outlives the service. */
    private fun saveState(allowEmpty: Boolean = false) {
        if (!::exo.isInitialized || restoring?.isActive == true) return
        if (!allowEmpty && exo.mediaItemCount == 0) return
        val ended = exo.playbackState == Player.STATE_ENDED
        val snap = snapshot(ended)
        val occurrences = queueForSave().occurrences
        val current = exo.currentMediaItem
        val id = current?.mediaId
        val pos = exo.currentPosition
        val dur = if (exo.isCurrentMediaItemLive) C.TIME_UNSET else exo.duration
        // The queued write only needs captured playback data and the process-wide engine.
        val appEngine = engine
        bookmarks.enqueueQueueSave(current?.bookmarkItem()?.takeUnless { ended }, snap.positionMs) { position, settled ->
            appEngine.playbackState.save(snap.copy(positionMs = position), occurrences)
            if (settled && id != null && dur != C.TIME_UNSET && dur > LONG_TRACK_MS) {
                appEngine.library.savePosition(id, if (dur - pos < 15_000) 0 else pos)
            }
        }
    }

    private fun startPeriodicSave() {
        scope.launch {
            while (isActive) {
                delay(10_000)
                if (exo.isPlaying) {
                    flushListening()
                    saveState()
                }
            }
        }
    }

    private fun restoreIfEmpty() {
        if (exo.mediaItemCount > 0) return
        val revision = queueRevision
        val previousSave = engine.playbackSaves.lastSave
        restoring = scope.launch {
            try {
                // The previous service may still be persisting its final snapshot.
                previousSave?.join()
                val (snap, items) = engine.playbackState.loadForRestore { snapshot ->
                    withContext(Dispatchers.IO) { buildItems(snapshot) }
                } ?: return@launch
                if (items.isEmpty() || exo.mediaItemCount > 0 || revision != queueRevision) return@launch
                val start = snap.startIn(items)
                applyingRestore = true
                exo.setMediaItems(items, start.index, startPosition(start.positionMs))
                player.restoreShuffleFlag(snap.shuffle, snap.originalOrder, snap.originalOrderIndices, snap.queueIds)
                exo.repeatMode = snap.repeat.toPlayer()
                exo.setPlaybackSpeed(snap.speed.coerceIn(0.25f, 3f))
                // Not prepared: avoids network use and a notification until the user presses play
                // (Media3 prepares automatically on play).
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "Restore failed", e)
            } finally {
                applyingRestore = false
            }
        }
    }

    private fun PlaybackSnapshot.startIn(items: List<MediaItem>) =
        QueueStart.after(queueIds, index, positionMs, items.mapTo(HashSet()) { it.mediaId })

    private suspend fun buildItems(snapshot: PlaybackSnapshot): List<MediaItem> {
        val rows = engine.library.getEntities(snapshot.queueIds)
        val saved = if (snapshot.streams.isEmpty()) emptySet() else rows.mapTo(HashSet()) { it.id }
        return snapshot.restoredTracks(rows).map {
            val stream = it.id in snapshot.streams && it.id !in saved
            MediaItems.fromEntity(this, engine.storage, it).asNewOccurrence(stream)
        }
    }

    /** Media3 turns Android Auto's playFromSearch and prepareFromSearch into an item with a query and no id. */
    private suspend fun resolveSearch(
        request: PlaybackSearch,
        controller: MediaSession.ControllerInfo,
    ): MediaSession.MediaItemsWithStartPosition {
        if (request.resume) {
            restoring?.join()
            if (exo.mediaItemCount > 0) {
                val queue = player.itemsForResumption()
                val ended = exo.playbackState == Player.STATE_ENDED
                return MediaSession.MediaItemsWithStartPosition(
                    queue, if (ended) 0 else exo.currentMediaItemIndex, if (ended) 0L else exo.currentPosition,
                )
            }
        }
        val (tracks, occurrences) = withContext(Dispatchers.IO) {
            if (request.resume) {
                val limit = 50
                val reserved = QueueOccurrences(limit)
                return@withContext engine.db.tracks().recent(limit) to reserved
            }
            val playlists = engine.db.playlists()
            val playlistId = request.playlistId(playlists.playlists())
            val ids = when {
                playlistId != null -> playlists.trackIds(playlistId)
                request.playlistOnly -> emptyList()
                else -> request.trackIds(engine.db.tracks().searchable())
            }
            val reserved = QueueOccurrences(ids.size)
            engine.library.getEntities(ids) to reserved
        }
        if (tracks.isEmpty()) {
            val message = "No matching music in your library."
            session?.sendError(controller, SessionError(SessionError.ERROR_BAD_VALUE, message))
            // A failed request leaves the existing queue intact. Returning an empty list would clear it.
            throw UnsupportedOperationException(message)
        }
        val items = withContext(Dispatchers.IO) {
            tracks.mapIndexed { index, track ->
                MediaItems.fromEntity(this@PlaybackService, engine.storage, track)
                    .asNewOccurrence(occurrence = occurrences[index])
            }
        }
        return MediaSession.MediaItemsWithStartPosition(items, 0, bookmarks.resumePosition(tracks.first().id))
    }

    // ---- player events ----

    private val listener = object : Player.Listener {
        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                queueRevision++
                storedQueue = null
                // An explicit playlist wins even if it is cleared again before the database read finishes.
                if (!applyingRestore) restoring?.cancel()
                bookmarks.onPlaylistChanged(exo.currentMediaItem?.bookmarkItem())
                publishExtras()
            }
        }

        override fun onEvents(player: Player, events: Player.Events) {
            bookmarks.finishEventBatch()
            // The periodic save only runs while playing. Persist edits made while paused too.
            if (events.containsAny(
                    Player.EVENT_TIMELINE_CHANGED, Player.EVENT_POSITION_DISCONTINUITY,
                    Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED, Player.EVENT_REPEAT_MODE_CHANGED,
                    Player.EVENT_PLAYBACK_PARAMETERS_CHANGED,
                )
            ) {
                pendingSave?.cancel()
                pendingSave = scope.launch {
                    delay(250) // coalesce the moves in a shuffle or a series of seeks
                    saveState()
                }
            }
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            spectrum.speed = playbackParameters.speed
            haptics.speed = playbackParameters.speed
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            bookmarks.onDiscontinuity(reason, oldPosition.mediaItem?.mediaId, oldPosition.windowUid != newPosition.windowUid)
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (mediaItem != null && trackResolver.hasStaleServerBuffer(mediaItem.serverSourceKey)) {
                closeRemoteSource(mediaItem.mediaId)
            }
            // Skipping or replacing the armed occurrence must not put a later track to sleep.
            if (sleepAtEndOfTrack && sleepOccurrence != mediaItem?.queueOccurrence) setSleepAtEndOfTrack(false)
            countedCurrent = false
            errorRetries = 0
            // Credit the time so far to the track that just ended, then start timing the new one.
            stopListening()
            if (exo.isPlaying) startListening()
            // Playlist starts and service restore already provide their own starting position.
            bookmarks.onTransition(mediaItem?.bookmarkItem(), reason, exo.playerError != null) { item, resume ->
                if (exo.currentMediaItem?.bookmarkItem() == item && exo.currentPosition < BOOKMARK_SEEK_WINDOW_MS) exo.seekTo(resume)
            }
            if (mediaItem == null) {
                favoriteJob?.cancel()
                trackResolver.retainOnly(emptySet())
                saveState(allowEmpty = true)
                return
            }
            val id = mediaItem.mediaId
            trackResolver.retainOnly(setOf(id))
            updateWakeMode(mediaItem)
            if (exo.isPlaying) countPlay()
            refreshFavorite(id)
            saveState()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            spectrum.onPlayingChanged(isPlaying)
            haptics.onPlayingChanged(isPlaying)
            if (isPlaying) {
                playingSince = SystemClock.elapsedRealtime()
                consecutiveSkips = 0
                countPlay()
                startListening()
            } else {
                forgiveErrors()
                playingSince = 0
                stopListening()
                saveState()
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM && sleepAtEndOfTrack) {
                setSleepAtEndOfTrack(false)
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) {
                // Replaying a single item may seek within the same window without a transition.
                countedCurrent = false
                bookmarks.onQueueEnded(exo.currentMediaItem?.mediaId, exo.currentPosition, exo.duration)
                if (sleepAtEndOfTrack) setSleepAtEndOfTrack(false)
                // playWhenReady is false when a sleep timer paused at the end, which must not loop.
                else if (wrapsQueue() && exo.playWhenReady) {
                    exo.seekToDefaultPosition(0)
                    exo.play()
                }
            }
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = updateButtons()
        override fun onRepeatModeChanged(repeatMode: Int) = updateButtons()
        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            releaseLoudness(); applyLoudness()
        }

        override fun onPlayerError(error: PlaybackException) {
            val item = exo.currentMediaItem
            val id = item?.mediaId
            Log.w(TAG, "Playback error on $id: ${error.errorCodeName}", error)
            if (id == null) return
            if (trackResolver.hasStaleServerBuffer(item.serverSourceKey)) {
                closeRemoteSource(id)
                return
            }
            forgiveErrors()
            val httpRejected = error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
                (error.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode in listOf(401, 403, 404, 410)
            val offline = error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
                generateSequence<Throwable>(error) { it.cause }.any { it is AllSourcesFailedException && it.isNetworkOnly } ||
                ErrorText.isNetwork(error)
            val wasPlaying = exo.playWhenReady
            live.leave()
            when {
                errorRetries < MAX_ERROR_RETRIES -> {
                    errorRetries++
                    trackResolver.invalidate(id, rejected = httpRejected || errorRetries > 1)
                    exo.prepare()
                    if (wasPlaying) exo.play()
                }
                // No connectivity: stay on this track (the user can press play again) instead of burning through the queue.
                offline -> giveUp(id)
                (exo.hasNextMediaItem() || wrapsQueue()) && consecutiveSkips < exo.mediaItemCount -> {
                    consecutiveSkips++
                    errorRetries = 0
                    trackResolver.clearExclusions(id)
                    if (exo.hasNextMediaItem()) exo.seekToNextMediaItem() else exo.seekToDefaultPosition(0)
                    exo.prepare()
                    if (wasPlaying) exo.play()
                }
                else -> giveUp(id)
            }
        }
    }

    /** Playback that ran for a while after an error had recovered, so a later error gets its full set of retries. */
    private fun forgiveErrors() {
        if (playingSince > 0 && SystemClock.elapsedRealtime() - playingSince > RECOVERED_MS) errorRetries = 0
    }

    /** Stops on [id], forgetting its failed stream so that pressing play again starts from scratch. */
    private fun giveUp(id: String) {
        trackResolver.invalidate(id, rejected = false)
        trackResolver.clearExclusions(id)
        errorRetries = 0
    }

    private fun wrapsQueue() = loopQueue && exo.repeatMode == Player.REPEAT_MODE_OFF && exo.mediaItemCount > 1

    private fun countPlay() {
        if (countedCurrent) return
        val id = exo.currentMediaItem?.mediaId ?: return
        countedCurrent = true
        val meta = exo.currentMediaItem?.mediaMetadata
        val title = meta?.title?.toString().orEmpty()
        val channel = meta?.artist?.toString().orEmpty()
        val day = LocalDate.now().toEpochDay()
        val playSequence = engine.library.captureListeningPlay()
        engine.scope.launch {
            engine.library.markPlayed(id)
            runCatching { engine.library.recordPlay(id, title, channel, day, playSequence) }
                .onFailure { Log.w(TAG, "Couldn't record a play", it) }
            // Songs from the listener's server count there too.
            engine.navidromeBackend.scrobble(id)
        }
    }

    // ---- listening stats: wall-clock time spent actually playing, credited per track and day ----

    private var listening: ListeningSession? = null

    private fun listeningClockSample() = ListeningClockSample(SystemClock.elapsedRealtime(), ZonedDateTime.now())

    private fun startListening() {
        if (listening != null) return
        val item = exo.currentMediaItem ?: return
        listening = ListeningSession(
            item.mediaId,
            item.mediaMetadata.title?.toString().orEmpty(),
            item.mediaMetadata.artist?.toString().orEmpty(),
            listeningClockSample(),
        )
    }

    /** Records the time since the last flush; keeps timing. Called often so a killed process loses little. */
    private fun flushListening() {
        val current = listening ?: return
        val interval = current.flush(listeningClockSample()) ?: return
        val appEngine = engine
        appEngine.scope.launch {
            runCatching { appEngine.library.recordListening(current.id, current.title, current.channel, interval) }
                .onFailure { Log.w(TAG, "Couldn't record listening time", it) }
        }
    }

    private fun stopListening() {
        flushListening()
        listening = null
    }

    private fun updateWakeMode(item: MediaItem) {
        val downloaded = item.mediaMetadata.extras?.getBoolean(MediaItems.EXTRA_DOWNLOADED) == true
        exo.setWakeMode(if (downloaded) C.WAKE_MODE_LOCAL else C.WAKE_MODE_NETWORK)
    }

    private fun MediaItem.bookmarkItem() = PlaybackBookmarks.Item(mediaId, queueOccurrence)

    /**
     * Follows whether the current track is a favourite, so the notification's heart also reflects changes made
     * elsewhere (the app's own player, the home screen widget).
     */
    private fun refreshFavorite(id: String) {
        favoriteJob?.cancel()
        favoriteJob = scope.launch {
            engine.library.track(id).map { it?.favorite == true }.distinctUntilChanged().collect { favorite ->
                if (exo.currentMediaItem?.mediaId != id || favorite == currentFavorite) return@collect
                currentFavorite = favorite
                updateButtons()
            }
        }
    }

    // ---- custom buttons (shuffle / repeat / favorite) ----

    private fun buttons(): List<CommandButton> {
        val shuffle = CommandButton.Builder(if (::exo.isInitialized && exo.shuffleModeEnabled) CommandButton.ICON_SHUFFLE_ON else CommandButton.ICON_SHUFFLE_OFF)
            .setDisplayName("Shuffle")
            .setSessionCommand(SessionCommand(Commands.TOGGLE_SHUFFLE, Bundle.EMPTY))
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build()
        val repeatIcon = when (if (::exo.isInitialized) exo.repeatMode else Player.REPEAT_MODE_OFF) {
            Player.REPEAT_MODE_ALL -> CommandButton.ICON_REPEAT_ALL
            Player.REPEAT_MODE_ONE -> CommandButton.ICON_REPEAT_ONE
            else -> CommandButton.ICON_REPEAT_OFF
        }
        val repeat = CommandButton.Builder(repeatIcon)
            .setDisplayName("Repeat")
            .setSessionCommand(SessionCommand(Commands.CYCLE_REPEAT, Bundle.EMPTY))
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build()
        val favorite = CommandButton.Builder(if (currentFavorite) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED)
            .setDisplayName(if (currentFavorite) "Remove from favorites" else "Add to favorites")
            .setSessionCommand(SessionCommand(Commands.TOGGLE_FAVORITE, Bundle.EMPTY))
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build()
        return listOf(shuffle, repeat, favorite)
    }

    private fun updateButtons() {
        session?.setMediaButtonPreferences(buttons())
    }

    // ---- sleep timer ----

    private fun setSleepTimer(minutes: Int) {
        sleepJob?.cancel()
        sleepJob = null
        // Called off or restarted while already fading: bring the volume back.
        fadingFrom?.let { exo.volume = it }
        fadingFrom = null
        if (minutes <= 0) {
            sleepEndsAt = null
            publishExtras()
            return
        }
        val endsAt = System.currentTimeMillis() + minutes * 60_000L
        sleepEndsAt = endsAt
        publishExtras()
        sleepJob = scope.launch {
            delay((endsAt - System.currentTimeMillis() - FADE_MS).coerceAtLeast(0))
            // Gentle fade-out, then pause and restore volume.
            val startVol = exo.volume
            fadingFrom = startVol
            val steps = 20
            repeat(steps) { i ->
                exo.volume = startVol * (1f - (i + 1f) / steps)
                delay(FADE_MS / steps)
            }
            exo.pause()
            exo.volume = startVol
            fadingFrom = null
            sleepEndsAt = null
            sleepJob = null
            publishExtras()
        }
    }

    private fun setSleepAtEndOfTrack(enabled: Boolean) {
        sleepOccurrence = if (enabled) exo.currentMediaItem?.queueOccurrence?.takeIf { it != 0L } else null
        exo.pauseAtEndOfMediaItems = sleepAtEndOfTrack
        publishExtras()
    }

    private fun publishExtras() {
        session?.sessionExtras = Bundle().apply {
            putLong(Commands.EXTRA_SLEEP_ENDS_AT, sleepEndsAt ?: 0L)
            putBoolean(Commands.EXTRA_SLEEP_END_OF_TRACK, sleepAtEndOfTrack)
            putLong(Commands.EXTRA_QUEUE_REVISION, queueRevision)
        }
    }

    /** Validate and edit on the player thread so a second controller cannot intervene. */
    private fun editQueue(action: String, args: Bundle): Boolean {
        val size = exo.mediaItemCount
        val current = exo.currentMediaItemIndex
        if (current !in 0 until size || args.getInt(Commands.ARG_INDEX, -1) != current ||
            args.getLong(Commands.EXTRA_QUEUE_REVISION, -1L) != queueRevision
        ) return false
        val signature = queueSignature(size) { exo.getMediaItemAt(it).queueOccurrence } ?: return false
        if (!signature.contentEquals(args.getByteArray(Commands.ARG_OCCURRENCES))) return false
        val from = args.getInt(Commands.ARG_FROM, -1)
        val to = args.getInt(Commands.ARG_TO, -1)
        when {
            action == Commands.CLEAR_UP_NEXT && current < size - 1 -> exo.removeMediaItems(current + 1, size)
            action == Commands.REMOVE_FROM_QUEUE && from in 0 until size && from != current -> exo.removeMediaItem(from)
            action == Commands.MOVE_IN_QUEUE && from in 0 until size && to in 0 until size -> exo.moveMediaItem(from, to)
            else -> return false
        }
        return true
    }

    // ---- session callback ----

    private val callback = object : MediaLibrarySession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
                .add(SessionCommand(Commands.TOGGLE_SHUFFLE, Bundle.EMPTY))
                .add(SessionCommand(Commands.CYCLE_REPEAT, Bundle.EMPTY))
                .add(SessionCommand(Commands.TOGGLE_FAVORITE, Bundle.EMPTY))
                .add(SessionCommand(Commands.SET_SLEEP_TIMER, Bundle.EMPTY))
                .add(SessionCommand(Commands.SET_SLEEP_END_OF_TRACK, Bundle.EMPTY))
                .apply {
                    if (controller.packageName == packageName) {
                        add(SessionCommand(Commands.CLEAR_UP_NEXT, Bundle.EMPTY))
                        add(SessionCommand(Commands.REMOVE_FROM_QUEUE, Bundle.EMPTY))
                        add(SessionCommand(Commands.MOVE_IN_QUEUE, Bundle.EMPTY))
                    }
                }
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(commands)
                .setMediaButtonPreferences(buttons())
                .build()
        }

        override fun onPostConnect(session: MediaSession, controller: MediaSession.ControllerInfo) {
            publishExtras()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                Commands.TOGGLE_SHUFFLE -> player.shuffleModeEnabled = !player.shuffleModeEnabled
                Commands.CYCLE_REPEAT -> exo.repeatMode = when (exo.repeatMode) {
                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                    else -> Player.REPEAT_MODE_OFF
                }
                Commands.TOGGLE_FAVORITE -> {
                    val id = exo.currentMediaItem?.mediaId ?: return Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
                    // The heart follows the library (see refreshFavorite), so it only fills in for a track that's saved there.
                    engine.scope.launch { engine.library.getEntity(id)?.let { engine.library.setFavorite(id, !it.favorite) } }
                }
                Commands.CLEAR_UP_NEXT, Commands.REMOVE_FROM_QUEUE, Commands.MOVE_IN_QUEUE -> {
                    if (!editQueue(customCommand.customAction, args)) {
                        return Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
                    }
                }
                Commands.SET_SLEEP_TIMER -> setSleepTimer(args.getInt(Commands.ARG_MINUTES, 0))
                Commands.SET_SLEEP_END_OF_TRACK -> {
                    val enabled = args.getBoolean(Commands.ARG_ENABLED, false)
                    val expected = args.getLong(Commands.ARG_OCCURRENCE, 0L)
                    if (enabled && expected != 0L && expected != exo.currentMediaItem?.queueOccurrence) {
                        return Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
                    }
                    setSleepAtEndOfTrack(enabled)
                }
                else -> return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        /** Rebuild every incoming item from the database (controllers only send ids + metadata). */
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = scope.future {
            val occurrences = QueueOccurrences(mediaItems.size)
            val playNext = if (controller.packageName == packageName) mediaItems.firstOrNull()?.queueRequest else null
            if (playNext != null) restoring?.join()
            val items = withContext(Dispatchers.IO) {
                val byId = engine.library.getEntities(mediaItems.map { it.mediaId }.distinct()).associateBy { it.id }
                mediaItems.mapIndexed { index, item ->
                    val resolved = byId[item.mediaId]?.let { MediaItems.fromEntity(this@PlaybackService, engine.storage, it) }
                        ?: item.buildUpon().setUri(MediaItems.trackUri(item.mediaId)).build()
                    resolved.asNewOccurrence(stream = item.mediaId !in byId, occurrence = occurrences[index])
                }.toMutableList()
            }
            if (playNext != null && items.isNotEmpty()) {
                val first = items.first()
                val startMs = if (exo.mediaItemCount == 0) bookmarks.resumePosition(first.mediaId) else 0L
                items[0] = first.buildUpon().setTag(QueueAddition(playNext, startMs)).build()
            }
            items
        }

        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            val request = mediaItems.singleOrNull()?.requestMetadata
            request?.searchQuery?.let { return@future resolveSearch(PlaybackSearch.from(it, request.extras), controller) }
            val ids = mediaItems.map { it.mediaId }
            // Expand a browsed folder (e.g. Android Auto tapping a playlist) into its tracks.
            val expanded = if (mediaItems.size == 1 && BrowseTree.isFolder(ids[0])) BrowseTree.tracksIn(engine, ids[0]).map { it.id } else ids
            val occurrences = QueueOccurrences(expanded.size)
            val items = withContext(Dispatchers.IO) {
                val byId = engine.library.getEntities(expanded.distinct()).associateBy { it.id }
                val sent = mediaItems.associateBy { it.mediaId }
                expanded.mapIndexedNotNull { index, id ->
                    val resolved = byId[id]?.let { MediaItems.fromEntity(this@PlaybackService, engine.storage, it) }
                        ?: sent[id]?.buildUpon()?.setUri(MediaItems.trackUri(id))?.build()
                    resolved?.asNewOccurrence(stream = id !in byId, occurrence = occurrences[index])
                }
            }
            val idx = if (expanded === ids) startIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0)) else 0
            var pos = startPositionMs
            if (pos == C.TIME_UNSET) {
                pos = items.getOrNull(idx)?.mediaId?.let { bookmarks.resumePosition(it) }?.takeIf { it > 0 } ?: C.TIME_UNSET
            }
            MediaSession.MediaItemsWithStartPosition(items, if (startIndex == C.INDEX_UNSET) C.INDEX_UNSET else idx, pos)
        }

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            // Startup owns the single database lookup and installs the saved shuffle order. A second
            // lookup here could finish later and replace a queue the listener has just chosen.
            restoring?.join()
            val items = player.itemsForResumption()
            if (items.isEmpty()) throw UnsupportedOperationException("Nothing to resume")
            MediaSession.MediaItemsWithStartPosition(items, exo.currentMediaItemIndex, exo.currentPosition)
        }

        // ---- browse tree (Android Auto / Wear / Bluetooth browsers) ----

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> =
            Futures.immediateFuture(LibraryResult.ofItem(MediaItems.folder(BrowseTree.ROOT, "Listen"), params))

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> = scope.future {
            BrowseTree.folderItem(engine, mediaId)?.let { return@future LibraryResult.ofItem(it, null) }
            val e = engine.library.getEntity(mediaId) ?: return@future LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
            LibraryResult.ofItem(withContext(Dispatchers.IO) { MediaItems.fromEntity(this@PlaybackService, engine.storage, e) }, null)
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
            val children = withContext(Dispatchers.IO) { BrowseTree.children(this@PlaybackService, engine, parentId) }
                ?: return@future LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
            val from = (page * pageSize).coerceAtLeast(0)
            val slice = if (pageSize <= 0 || pageSize == Int.MAX_VALUE) children else children.drop(from).take(pageSize)
            LibraryResult.ofItemList(ImmutableList.copyOf(slice), params)
        }
    }

    companion object {
        private const val TAG = "PlaybackService"
        private const val MAX_ERROR_RETRIES = 2
        private const val RECOVERED_MS = 30_000L
        private const val FADE_MS = 8_000L
        private const val NORMALIZE_GAIN_MB = 600
    }
}

private const val LONG_TRACK_MS = 10 * 60_000L

private fun resumePositionFor(e: TrackEntity): Long {
    val durMs = e.durationSec * 1000
    return if (durMs > LONG_TRACK_MS && e.lastPositionMs in BOOKMARK_SEEK_WINDOW_MS until (durMs - 15_000)) e.lastPositionMs else 0
}

private fun RepeatMode.toPlayer() = when (this) {
    RepeatMode.OFF -> Player.REPEAT_MODE_OFF
    RepeatMode.ALL -> Player.REPEAT_MODE_ALL
    RepeatMode.ONE -> Player.REPEAT_MODE_ONE
}

/** Custom session commands shared by the service and [MediaControllerPlayer]. */
object Commands {
    const val TOGGLE_SHUFFLE = "dev.ytlisten.TOGGLE_SHUFFLE"
    const val CYCLE_REPEAT = "dev.ytlisten.CYCLE_REPEAT"
    const val TOGGLE_FAVORITE = "dev.ytlisten.TOGGLE_FAVORITE"
    const val SET_SLEEP_TIMER = "dev.ytlisten.SET_SLEEP_TIMER"
    const val SET_SLEEP_END_OF_TRACK = "dev.ytlisten.SET_SLEEP_END_OF_TRACK"
    const val CLEAR_UP_NEXT = "dev.ytlisten.CLEAR_UP_NEXT"
    const val REMOVE_FROM_QUEUE = "dev.ytlisten.REMOVE_FROM_QUEUE"
    const val MOVE_IN_QUEUE = "dev.ytlisten.MOVE_IN_QUEUE"
    const val ARG_OCCURRENCES = "occurrences"
    const val ARG_OCCURRENCE = "occurrence"
    const val ARG_FROM = "from"
    const val ARG_TO = "to"
    const val EXTRA_QUEUE_REVISION = "queue_revision"
    const val ARG_INDEX = "index"
    const val ARG_MINUTES = "minutes"
    const val ARG_ENABLED = "enabled"
    const val EXTRA_SLEEP_ENDS_AT = "sleep_ends_at"
    const val EXTRA_SLEEP_END_OF_TRACK = "sleep_end_of_track"
}

/** Browse tree: root → All songs / Favorites / Playlists → playlist → tracks. */
@UnstableApi
object BrowseTree {
    const val ROOT = "root"
    private const val ALL = "all"
    private const val FAVORITES = "favorites"
    private const val PLAYLISTS = "playlists"
    private const val PLAYLIST_PREFIX = "playlist:"

    fun isFolder(id: String) = id == ROOT || id == ALL || id == FAVORITES || id == PLAYLISTS || id.startsWith(PLAYLIST_PREFIX)

    suspend fun folderItem(engine: Engine, id: String): MediaItem? = when {
        id == ROOT -> MediaItems.folder(ROOT, "Listen")
        id == ALL -> MediaItems.folder(ALL, "All songs", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
        id == FAVORITES -> MediaItems.folder(FAVORITES, "Favorites", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
        id == PLAYLISTS -> MediaItems.folder(PLAYLISTS, "Playlists", MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS)
        id.startsWith(PLAYLIST_PREFIX) -> {
            val pid = id.removePrefix(PLAYLIST_PREFIX).toLongOrNull()
            engine.db.playlists().playlists().firstOrNull { it.id == pid }?.let { MediaItems.folder(id, it.name, MediaMetadata.MEDIA_TYPE_PLAYLIST) }
        }
        else -> null
    }

    suspend fun tracksIn(engine: Engine, folderId: String): List<TrackEntity> = when {
        folderId == ALL -> engine.db.tracks().recent(500)
        folderId == FAVORITES -> engine.db.tracks().favorites()
        folderId.startsWith(PLAYLIST_PREFIX) -> {
            val pid = folderId.removePrefix(PLAYLIST_PREFIX).toLongOrNull() ?: return emptyList()
            engine.library.getEntities(engine.db.playlists().trackIds(pid))
        }
        else -> emptyList()
    }

    suspend fun children(context: android.content.Context, engine: Engine, parentId: String): List<MediaItem>? = when {
        parentId == ROOT -> listOf(
            MediaItems.folder(ALL, "All songs"),
            MediaItems.folder(FAVORITES, "Favorites"),
            MediaItems.folder(PLAYLISTS, "Playlists", MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS),
        )
        parentId == PLAYLISTS -> engine.db.playlists().playlists().map { MediaItems.folder(PLAYLIST_PREFIX + it.id, it.name, MediaMetadata.MEDIA_TYPE_PLAYLIST) }
        isFolder(parentId) -> tracksIn(engine, parentId).map { MediaItems.fromEntity(context, engine.storage, it) }
        else -> null
    }
}
