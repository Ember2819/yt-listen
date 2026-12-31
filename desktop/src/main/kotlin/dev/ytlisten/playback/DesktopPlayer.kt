package dev.ytlisten.playback

import dev.ytlisten.core.AudioSpectrum
import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.LIVE_EDGE_MS
import dev.ytlisten.core.NavidromeId
import dev.ytlisten.core.PlayerController
import dev.ytlisten.core.PlayerState
import dev.ytlisten.core.RepeatMode
import dev.ytlisten.core.Settings
import dev.ytlisten.core.SoundCloudId
import dev.ytlisten.core.XId
import dev.ytlisten.core.Track
import dev.ytlisten.core.behindLiveMs
import dev.ytlisten.core.sameQueueAs
import dev.ytlisten.data.Engine
import dev.ytlisten.data.ListeningClockSample
import dev.ytlisten.data.ListeningSession
import dev.ytlisten.data.PlaybackSnapshot
import dev.ytlisten.extract.AllSourcesFailedException
import dev.ytlisten.extract.ErrorText
import dev.ytlisten.extract.ResolvedStream
import dev.ytlisten.extract.Subsonic
import dev.ytlisten.platform.AppLog
import dev.ytlisten.platform.elapsedRealtime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.concurrent.atomic.AtomicBoolean

/** One command loop owns queue and clock state. A child on IO owns each active decode. */
class DesktopPlayer internal constructor(
    private val engine: Engine,
    private val resolve: suspend (id: String, exclude: Set<String>, useCache: Boolean) -> ResolvedStream =
        { id, exclude, useCache -> engine.resolver.resolve(id, exclude = exclude, useCache = useCache) },
    private val sinkFactory: () -> DesktopPcmSink = ::DesktopJavaSoundSink,
) : PlayerController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val commands = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val finished = CompletableDeferred<Unit>()
    private val saves = PlaybackSaveSequence(scope)
    private val stateFlow = MutableStateFlow(PlayerState(queueRevision = -1))
    override val state = stateFlow.asStateFlow()

    private val playbackErrors = MutableSharedFlow<String>(extraBufferCapacity = 1)
    internal val errors = playbackErrors.asSharedFlow()
    private val seeks = MutableSharedFlow<Long>(extraBufferCapacity = 16)
    internal val seekEvents = seeks.asSharedFlow()
    private val stopped = MutableStateFlow(false)
    internal val mediaStopped = stopped.asStateFlow()

    private val gain = MutableStateFlow(1f)
    internal val volumeChanges = gain.asStateFlow()
    var volume: Float
        get() = gain.value
        set(value) {
            if (value.isFinite()) gain.value = value.coerceIn(0f, 1f)
        }

    @Volatile private var sleepGain = 1f
    private var sleepDeadline: Long? = null
    private var sleepEndsAt: Long? = null
    private var sleepOccurrence: Long? = null
    private var settings = Settings()

    private var entries = emptyList<DesktopQueueEntry>()
    private var originalOrder: List<Long>? = null
    private var index = -1
    private var revision = 0L
    private var shuffle = false
    private var repeat = RepeatMode.OFF
    private var speed = 1f
    private var position = 0L
    private var duration = 0L
    private var buffered = 0L
    /** When what is playing was live, on the [elapsedRealtime] clock. Null unless the current track is a livestream. */
    private var liveMoment: Long? = null
    private var playing = false
    private var buffering = false
    private var ended = false
    private var sleptAtEnd = false
    private var failed = false
    private var canPersist = false

    private val selection = MutableStateFlow(QueueTrackSelection(emptySet()))
    private var libraryTracks = emptyMap<String, Track>()
    private var observedIds = emptySet<String>()
    private var visibleQueue = emptyList<Track>()
    private var occurrences = emptyList<Long>()
    private var queueIds = emptyList<String>()
    private val current get() = entries.getOrNull(index)

    private class Attempt(val session: Long?, val start: Long) {
        @Volatile var remoteSession: Long? = null
        @Volatile var resolved: ResolvedStream? = null
        @Volatile var decoding = false
        @Volatile var local = false
        @Volatile var live: DesktopLiveWindow? = null
        lateinit var pcm: DesktopPcmRun
        lateinit var job: Job
        var playedMs = 0L
        var stableSince: Long? = null
    }

    private enum class Outcome { END, UNAVAILABLE, OFFLINE, AUDIO_UNAVAILABLE, DECODER_UNAVAILABLE, STALE }

    private var attempt: Attempt? = null
    private var pinned: ResolvedStream? = null
    private var pinnedSession: Long? = null
    private var retries = 0
    private var retriedOutput = false
    private var ignoreLocal = false
    private var consecutiveSkips = 0
    private val exclusions = mutableSetOf<String>()
    private var counted = false
    private var listening: ListeningSession? = null
    private var lastProgress: ListeningClockSample? = null
    private var savedAt = 0L
    private val scrobbles = mutableSetOf<Job>()

    private val stopObservingAccount = engine.navidromeStore.sessions.beforeChange {
        val flushed = CompletableDeferred<Unit>()
        if (submit {
                try {
                    scrobbles.forEach { it.cancel() }
                    scrobbles.clear()
                    val current = attempt
                    if (current?.remoteSession?.let { it != engine.navidromeStore.sessionId } == true) {
                        pause()
                        currentTrack()?.let { engine.resolver.invalidate(it.id) }
                    }
                    pinned = null
                    pinnedSession = null
                } finally {
                    flushed.complete(Unit)
                }
            }
        ) {
            flushed.await()
        } else {
            finished.await()
        }
    }

    init {
        scope.launch {
            try {
                safely("Couldn't restore playback") { restore() }
                safely("Couldn't load playback settings") { settings = engine.settings.settings.first() }
                publish()
                observe()
                for (action in commands) safely("Desktop playback command failed", action)
            } finally {
                withContext(NonCancellable) {
                    commands.close()
                    try {
                        stopDecode()
                        saveSnapshot()
                        saves.lastSave?.join()
                        publish()
                    } finally {
                        stopObservingAccount()
                        scope.cancel()
                        finished.complete(Unit)
                    }
                }
            }
        }
    }

    private fun submit(action: suspend () -> Unit): Boolean = commands.trySend(action).isSuccess

    private fun command(action: suspend () -> Unit) {
        submit(action)
    }

    private suspend fun safely(message: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            AppLog.w(TAG, message)
        }
    }

    private fun observe() {
        scope.launch {
            engine.settings.settings.collect { next ->
                submit {
                    val restart = attempt != null &&
                        (next.skipSilence != settings.skipSilence || next.normalizeVolume != settings.normalizeVolume)
                    settings = next
                    if (restart) restartDecode()
                }
            }
        }
        scope.launch {
            observeQueueLibrary(selection, engine.library::tracksByIds).collect { snapshot ->
                submit {
                    if (selection.value === snapshot.selection) {
                        libraryTracks = snapshot.tracks
                        observedIds = snapshot.selection.ids
                        refreshMetadata()
                        publish()
                    }
                }
            }
        }
        scope.launch {
            val pending = AtomicBoolean()
            stateFlow.map { it.isPlaying || it.isBuffering || it.sleepTimerEndsAt != null }
                .distinctUntilChanged().collectLatest { active ->
                    if (!active) return@collectLatest
                    while (isActive) {
                        delay(TICK_MS)
                        if (!pending.compareAndSet(false, true)) continue
                        val accepted = submit {
                            try {
                                tick()
                            } finally {
                                pending.set(false)
                            }
                        }
                        if (!accepted) break
                    }
                }
        }
    }

    private suspend fun restore() {
        val (snapshot, restored) = engine.playbackState.loadForRestore { snapshot ->
            val reserved = QueueOccurrences(snapshot.queueIds.size)
            snapshot.restoreDesktopQueue(engine.library.getEntities(snapshot.queueIds), reserved)
        } ?: return
        entries = restored.entries
        index = if (entries.isEmpty()) -1 else restored.start.index
        originalOrder = restored.originalOrder
        shuffle = snapshot.shuffle
        repeat = snapshot.repeat
        speed = snapshot.speed
        setPosition(restored.start.positionMs)
        queueChanged()
        canPersist = true
    }

    private suspend fun buildEntries(tracks: List<Track>, reserved: QueueOccurrences): List<DesktopQueueEntry> {
        val rows = engine.library.getEntities(tracks.map { it.id }.distinct()).associateBy { it.id }
        return tracks.mapIndexed { i, track ->
            val saved = rows[track.id]
            DesktopQueueEntry(reserved[i], saved?.toTrack() ?: track.asStream(), saved == null)
        }
    }

    private fun Track.asStream() = copy(
        thumbnailUrl = thumbnailUrl?.takeUnless { NavidromeId.isSong(id) },
        downloadState = DownloadState.STREAMING, progress = 0f, localPath = null, fileSizeBytes = 0,
        errorMessage = null,
    )

    private fun queueChanged() {
        revision++
        occurrences = entries.map { it.occurrence }
        queueIds = entries.map { it.track.id }
        val ids = queueIds.toSet()
        if (ids != selection.value.ids) {
            libraryTracks = libraryTracks.filterKeys(ids::contains)
            observedIds = observedIds.intersect(ids)
            selection.value = QueueTrackSelection(ids)
        }
        refreshMetadata()
    }

    private fun refreshMetadata() {
        visibleQueue = entries.map { entry ->
            val track = entry.track
            libraryTracks[track.id] ?: if (track.id in observedIds) track.asStream() else track
        }
    }

    private fun currentTrack() = visibleQueue.getOrNull(index)

    private fun publish() {
        stateFlow.value = PlayerState(
            current = currentTrack(), queue = visibleQueue, currentIndex = index,
            queueRevision = revision, queueOccurrences = occurrences,
            isPlaying = playing, isBuffering = buffering, positionMs = position,
            durationMs = duration, bufferedMs = buffered, speed = speed, shuffle = shuffle, repeat = repeat,
            sleepTimerEndsAt = sleepEndsAt, sleepAtEndOfTrack = sleepOccurrence != null,
            isLive = liveMoment != null,
        )
    }

    private fun setPosition(ms: Long) {
        duration = (current?.track?.durationSec ?: 0).asDurationMs()
        position = boundPosition(ms)
        buffered = position
    }

    private fun Long.asDurationMs() = coerceIn(0, Long.MAX_VALUE / 1000) * 1000
    private fun boundPosition(ms: Long) = if (duration > 0) ms.coerceIn(0, duration) else ms.coerceAtLeast(0)

    private suspend fun bookmark(id: String): Long {
        saves.lastSave?.join()
        return try {
            engine.library.getEntity(id)?.let(::resumePositionFor) ?: 0
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            0
        }
    }

    private fun saveBookmark(completed: Boolean = false) {
        val track = currentTrack() ?: return
        if (liveMoment != null) return
        if (!completed && duration <= LONG_TRACK_MS) return
        val bookmark = if (completed || duration - position < 15_000) 0 else position
        saves.enqueue { safely("Couldn't save playback position") { engine.library.savePosition(track.id, bookmark) } }
    }

    private fun saveSnapshot() {
        if (!canPersist) return
        val start = QueueStart.forSave(index.coerceAtLeast(0), if (liveMoment != null) 0 else position, ended)
        val snapshot = PlaybackSnapshot(
            queueIds = queueIds, index = start.index, positionMs = start.positionMs, shuffle = shuffle,
            repeat = repeat, speed = speed, streams = entries.queuedStreams(),
            originalOrderIndices = originalOrder?.let { indicesInOriginalOrder(it, occurrences) },
        )
        val identities = occurrences.toLongArray()
        saves.enqueue { safely("Couldn't save the playback queue") { engine.playbackState.save(snapshot, identities) } }
        saveBookmark(completed = ended || sleptAtEnd)
        savedAt = elapsedRealtime()
    }

    override fun playQueue(tracks: List<Track>, startIndex: Int, shuffle: Boolean) {
        if (tracks.isEmpty()) return
        val submitted = tracks.toList()
        val reserved = QueueOccurrences(submitted.size)
        command {
            val next = buildEntries(submitted, reserved)
            stopDecode()
            saveBookmark()
            entries = next
            index = startIndex.coerceIn(entries.indices)
            this.shuffle = shuffle
            originalOrder = null
            if (shuffle) shuffleEntries()
            queueChanged()
            resetSelection()
            setPosition(bookmark(checkNotNull(current).track.id))
            canPersist = true
            startDecode()
            saveSnapshot()
        }
    }

    override fun playNext(track: Track) = enqueue(listOf(track), playNext = true)
    override fun addToQueue(tracks: List<Track>) = enqueue(tracks, playNext = false)

    private fun enqueue(tracks: List<Track>, playNext: Boolean) {
        if (tracks.isEmpty()) return
        val submitted = tracks.toList()
        val reserved = QueueOccurrences(submitted.size)
        command {
            val additions = buildEntries(submitted, reserved)
            val wasEmpty = entries.isEmpty()
            val at = if (!wasEmpty && playNext) index + 1 else entries.size
            entries = entries.toMutableList().apply { addAll(at, additions) }
            if (wasEmpty) index = 0
            queueChanged()
            if (wasEmpty) {
                resetSelection()
                setPosition(bookmark(checkNotNull(current).track.id))
                startDecode()
            } else if (ended) {
                // The new suffix can be played from the current selection.
                ended = false
                sleptAtEnd = true
            }
            canPersist = true
            saveSnapshot()
            publish()
        }
    }

    override fun removeFromQueue(index: Int, expected: PlayerState) = command {
        if (index in entries.indices && index != this.index && expected.sameQueueAs(state.value)) {
            editEntries { removeAt(index) }
        }
    }

    override fun clearUpNext(expected: PlayerState) = command {
        if (index >= 0 && index < entries.lastIndex && expected.sameQueueAs(state.value)) {
            editEntries { subList(index + 1, size).clear() }
        }
    }

    override fun moveInQueue(from: Int, to: Int, expected: PlayerState) = command {
        if (from != to && from in entries.indices && to in entries.indices && expected.sameQueueAs(state.value)) {
            editEntries { add(to, removeAt(from)) }
        }
    }

    private fun editEntries(edit: MutableList<DesktopQueueEntry>.() -> Unit) {
        val selected = current?.occurrence
        entries = entries.toMutableList().apply(edit)
        index = entries.indexOfFirst { it.occurrence == selected }
        queueChanged()
        publish()
        saveSnapshot()
    }

    override fun setShuffle(enabled: Boolean) = command {
        if (shuffle == enabled) return@command
        val selected = current?.occurrence
        shuffle = enabled
        val previous = entries
        if (enabled) {
            shuffleEntries()
        } else {
            originalOrder?.let { order ->
                val byOccurrence = entries.associateBy { it.occurrence }
                val restored = order.mapNotNull(byOccurrence::get)
                val originalIds = order.toHashSet()
                entries = restored + entries.filter { it.occurrence !in originalIds }
            }
            originalOrder = null
        }
        index = entries.indexOfFirst { it.occurrence == selected }
        if (entries != previous) queueChanged()
        publish()
        saveSnapshot()
    }

    private fun shuffleEntries() {
        originalOrder = entries.map { it.occurrence }
        if (index !in entries.indices) return
        entries = listOf(entries[index]) + entries.filterIndexed { i, _ -> i != index }.shuffled()
        index = 0
    }

    override fun setRepeat(mode: RepeatMode) = command {
        repeat = mode
        publish()
        saveSnapshot()
    }

    override fun setSpeed(speed: Float) = command {
        if (!speed.isFinite()) return@command
        val next = speed.coerceIn(0.25f, 3f)
        if (next == this.speed) return@command
        this.speed = next
        if (attempt != null) restartDecode() else publish()
        saveSnapshot()
    }

    override fun playPause() = command { togglePlayback() }

    // Desktop controls can send repeated Play or Pause while the decoder is starting.
    // Decide on the command loop so a queued request cannot invert a later state.
    internal fun setPlaying(play: Boolean) = command {
        if (play != (attempt != null)) togglePlayback()
    }

    internal fun stopPlayback() = command {
        if (current == null) return@command
        stopDecode()
        resetSelection()
        setPosition(0L)
        stopped.value = true
        saveSnapshot()
        publish()
    }

    private suspend fun togglePlayback() {
        if (current == null) return
        when {
            attempt != null -> pause()
            ended -> select(0, resume = false, play = true)
            sleptAtEnd -> advanceAfterEnd(play = true)
            else -> {
                clearFailures()
                startDecode()
            }
        }
    }

    override fun next() = command { selectNext() }

    private suspend fun selectNext() {
        val next = nextIndex(wrap = repeat == RepeatMode.ALL)
        if (next != null && next != index) select(next, resume = true, play = attempt != null || failed)
    }

    override fun seekToLive() = command {
        if (liveMoment != null) seek(duration)
    }

    override fun previous() = command {
        if (current == null) return@command
        val previous = when {
            index > 0 -> index - 1
            repeat == RepeatMode.ALL && entries.size > 1 -> entries.lastIndex
            else -> null
        }
        // The start of a livestream is only as far back as it goes, which is no place to go back to.
        if (previous != null && (position <= 3_000 || failed || liveMoment != null)) {
            select(previous, resume = true, play = attempt != null || failed)
        } else if (!failed) {
            seek(if (liveMoment != null) duration else 0)
        }
    }

    override fun seekTo(positionMs: Long) = command {
        if (current != null) seek(positionMs)
    }

    internal fun seekByOccurrence(occurrence: Long, offsetMicros: Long) = command {
        if (current?.occurrence != occurrence) return@command
        val delta = offsetMicros / 1_000
        val target = position.coerceAtMost(Long.MAX_VALUE - delta.coerceAtLeast(0)) + delta
        if (duration > 0 && target > duration && liveMoment == null) selectNext() else seek(target.coerceAtLeast(0))
    }

    internal fun seekToOccurrence(occurrence: Long, positionMs: Long) = command {
        if (current?.occurrence == occurrence && positionMs >= 0 && (duration <= 0 || positionMs <= duration)) {
            seek(positionMs)
        }
    }

    override fun skipToQueueIndex(index: Int) = command {
        if (index in entries.indices) select(index, resume = index != this.index, play = true)
    }

    private suspend fun seek(ms: Long) {
        val wasPlaying = attempt != null
        stopDecode()
        position = boundPosition(ms)
        buffered = position
        if (liveMoment != null) liveMoment = elapsedRealtime() - behindLiveMs(position, duration)
        ended = false
        sleptAtEnd = false
        if (wasPlaying) startDecode() else publish()
        seeks.tryEmit(position)
        saveSnapshot()
    }

    private suspend fun select(next: Int, resume: Boolean, play: Boolean, completed: Boolean = false) {
        stopDecode()
        if (!completed) saveBookmark()
        index = next
        resetSelection()
        if (sleepOccurrence != current?.occurrence) sleepOccurrence = null
        setPosition(if (resume) current?.track?.id?.let { bookmark(it) } ?: 0L else 0L)
        if (play) startDecode() else publish()
        saveSnapshot()
    }

    private fun resetSelection() {
        stopped.value = false
        liveMoment = null
        ended = false
        sleptAtEnd = false
        counted = false
        pinned = null
        pinnedSession = null
        clearFailures()
    }

    private fun clearFailures() {
        retries = 0
        retriedOutput = false
        ignoreLocal = false
        consecutiveSkips = 0
        exclusions.clear()
        failed = false
    }

    override fun setSleepTimer(minutes: Int) = command {
        val length = minutes.coerceAtLeast(0) * 60_000L
        sleepDeadline = if (length > 0) elapsedRealtime() + length else null
        sleepEndsAt = if (length > 0) System.currentTimeMillis() + length else null
        sleepGain = 1f
        publish()
    }

    override fun setSleepAtEndOfTrack(enabled: Boolean) {
        val visible = state.value
        val target = visible.queueOccurrences.getOrNull(visible.currentIndex)
        command {
            if (!enabled || (target != null && target == current?.occurrence)) {
                sleepOccurrence = target.takeIf { enabled }
                publish()
            }
        }
    }

    private fun startDecode() {
        val track = currentTrack() ?: return
        stopped.value = false
        val id = track.id
        // A livestream has moved on since it was paused, maybe past the point of going back.
        val behind = liveMoment?.let { elapsedRealtime() - it }
        if (behind != null && speed > 1f && behind <= LIVE_EDGE_MS) speed = 1f
        val start = if (behind != null) 0 else position
        val expectedDuration = duration
        val useLocal = !ignoreLocal
        val account = engine.navidromeStore
        val session = account.sessionId.takeIf { NavidromeId.isSong(id) }
        val run = Attempt(session, start)
        val options = DesktopAudioOptions(speed, settings.skipSilence, settings.normalizeVolume)
        run.pcm = DesktopPcmRun(start, options, { volume * sleepGain }, {
            run.remoteSession?.let { it == account.sessionId } ?: true
        }, sinkFactory = sinkFactory)
        val cached = pinned?.takeIf { pinnedSession == session && it.expiresAt > System.currentTimeMillis() }
        val exclude = exclusions.toSet()
        val retrying = retries > 0
        attempt = run
        buffering = true
        playing = false
        failed = false
        publish()
        run.job = scope.launch(Dispatchers.IO) {
            val result = try {
                val file = if (useLocal) downloadedFile(id) else null
                run.local = file != null
                if (file == null) {
                    run.remoteSession = run.session
                    if (isStale(run)) {
                        submit { onFinished(run, Outcome.STALE) }
                        return@launch
                    }
                    run.resolved = cached ?: withTimeout(90_000) {
                        resolve(id, exclude, !retrying && exclude.isEmpty())
                    }
                }
                val stream = run.resolved
                if (stream?.isLive == true) {
                    run.live = DesktopLiveWindow(behind?.takeIf { it < expectedDuration } ?: 0)
                } else if (behind != null) {
                    submit { onStreamEnded(run) }
                    return@launch
                }
                if (isStale(run)) Outcome.STALE else {
                    run.pcm.starting()
                    run.decoding = true
                    val decoded = run.pcm.play(
                        file, run.resolved, allowEmpty = run.live == null && expectedDuration > 0 && start >= expectedDuration,
                        live = run.live,
                    )
                    when {
                        isStale(run) -> Outcome.STALE
                        run.pcm.networkFailure -> Outcome.OFFLINE
                        decoded -> Outcome.END
                        else -> Outcome.UNAVAILABLE
                    }
                }
            } catch (_: TimeoutCancellationException) {
                Outcome.OFFLINE
            } catch (e: CancellationException) {
                if (!isStale(run)) throw e
                Outcome.STALE
            } catch (_: DesktopAudioUnavailable) {
                Outcome.AUDIO_UNAVAILABLE
            } catch (_: DesktopDecoderUnavailable) {
                Outcome.DECODER_UNAVAILABLE
            } catch (e: Exception) {
                if (run.pcm.networkFailure || ErrorText.isNetwork(e) || (e is AllSourcesFailedException && e.isNetworkOnly)) {
                    Outcome.OFFLINE
                } else {
                    Outcome.UNAVAILABLE
                }
            }
            submit { onFinished(run, result) }
        }
    }

    /** The livestream is over, so what is left of it plays from its recording, which runs up to where the stream did. */
    private suspend fun onStreamEnded(run: Attempt) {
        if (attempt !== run) return
        val behind = liveMoment?.let { elapsedRealtime() - it } ?: 0
        run.resolved?.let { duration = it.durationSec.asDurationMs() }
        stopDecode()
        liveMoment = null
        position = if (duration > 0) (duration - behind).coerceAtLeast(0) else 0
        buffered = position
        startDecode()
    }

    private suspend fun downloadedFile(id: String): File? {
        val path = engine.library.getEntity(id)?.downloadedAudioPath() ?: return null
        val file = File(path).canonicalFile
        val audioDir = engine.storage.audioDir.canonicalFile
        return file.takeIf { it.toPath().startsWith(audioDir.toPath()) }
    }

    private fun isStale(run: Attempt) = run.remoteSession?.let { it != engine.navidromeStore.sessionId } == true

    private suspend fun pause() {
        stopDecode()
        saveSnapshot()
        publish()
    }

    private suspend fun restartDecode() {
        stopDecode()
        startDecode()
    }

    private suspend fun stopDecode() {
        val run = attempt
        attempt = null
        if (run != null) {
            run.pcm.close()
            sample(run)
            run.job.cancel()
            run.job.join()
        }
        finishListening()
        playing = false
        buffering = false
        buffered = position
        AudioSpectrum.clear()
    }

    private suspend fun tick() {
        val now = elapsedRealtime()
        sleepDeadline?.let { end ->
            sleepGain = ((end - now).toFloat() / FADE_MS).coerceIn(0f, 1f)
            if (now >= end) {
                sleepDeadline = null
                sleepEndsAt = null
                sleepGain = 1f
                pause()
            }
        }
        val run = attempt ?: return
        if (isStale(run)) {
            onFinished(run, Outcome.STALE)
            return
        }
        sample(run)
        if (speed > 1f && liveMoment?.let { now - it < CAUGHT_UP_MS } == true) {
            // Any faster and it would run out over and over.
            speed = 1f
            restartDecode()
            return
        }
        if (run.decoding && now - run.pcm.progressAt > DECODER_TIMEOUT_MS) {
            onFinished(run, if (run.resolved != null) Outcome.OFFLINE else Outcome.UNAVAILABLE)
            return
        }
        if (playing && now - savedAt >= 10_000) {
            flushListening()
            saveSnapshot()
        }
        publish()
    }

    private fun sample(run: Attempt) {
        val sample = run.pcm.snapshot()
        run.resolved?.let {
            pinned = it
            pinnedSession = run.session
            if (it.durationSec > 0) duration = it.durationSec.asDurationMs()
        }
        val live = run.live
        if (live == null) {
            position = boundPosition(sample.positionMs)
            buffered = boundPosition(sample.bufferedMs)
        } else live.startedAt?.let { startedAt ->
            val moment = startedAt + sample.positionMs - run.start
            liveMoment = moment
            duration = live.lengthMs
            position = boundPosition(duration - (elapsedRealtime() - moment))
            buffered = boundPosition(position + sample.bufferedMs - sample.positionMs)
        }
        val played = sample.playedMs - run.playedMs
        run.playedMs = sample.playedMs
        val now = elapsedRealtime()
        // Some audio drivers publish their clock in bursts, less often than our UI tick.
        if (played == 0L && playing && now - (lastProgress?.elapsed ?: 0L) < 280L) return
        playing = played > 0
        buffering = !playing
        if (playing) {
            val clock = ListeningClockSample(now, ZonedDateTime.now())
            countPlay(run)
            if (listening == null) {
                val track = currentTrack() ?: return
                val start = ListeningClockSample(clock.elapsed - played, clock.wall.minusNanos(played * 1_000_000))
                listening = ListeningSession(track.id, track.title, track.channelName, start)
            }
            lastProgress = clock
            val stableSince = run.stableSince ?: clock.elapsed.also { run.stableSince = it }
            if (clock.elapsed - stableSince >= 30_000) retries = 0
            if (clock.elapsed - stableSince >= 3_000) {
                consecutiveSkips = 0
                retriedOutput = false
            }
        } else {
            run.stableSince = null
            finishListening()
        }
    }

    private fun countPlay(run: Attempt) {
        val track = currentTrack() ?: return
        if (counted) return
        counted = true
        val day = LocalDate.now().toEpochDay()
        val sequence = engine.library.captureListeningPlay()
        saves.enqueue {
            safely("Couldn't update play history") { engine.library.markPlayed(track.id) }
            safely("Couldn't record a play") {
                engine.library.recordPlay(track.id, track.title, track.channelName, day, sequence)
            }
        }
        val song = NavidromeId.songId(track.id) ?: return
        val store = engine.navidromeStore
        val session = run.session ?: return
        scrobbles.removeAll { it.isCompleted }
        scrobbles += scope.launch {
            safely("Couldn't scrobble a play") {
                val account = store.forSong(track.id) ?: return@safely
                if (store.sessionId == session && account.acceptsSong(track.id)) {
                    Subsonic.call(account, "scrobble", mapOf("id" to song, "submission" to "true"))
                }
            }
        }
    }

    private fun flushListening() {
        val current = listening ?: return
        val interval = current.flush(lastProgress ?: return) ?: return
        saves.enqueue {
            safely("Couldn't record listening time") {
                engine.library.recordListening(current.id, current.title, current.channel, interval)
            }
        }
    }

    private fun finishListening() {
        flushListening()
        listening = null
        lastProgress = null
    }

    private suspend fun onFinished(run: Attempt, outcome: Outcome) {
        if (attempt !== run) return
        stopDecode()
        val id = current?.track?.id ?: return
        when (outcome) {
            Outcome.END -> {
                // The decoder knows the precise duration after a full pass, including skipped silence.
                val actual = run.pcm.snapshot().positionMs
                if (actual > 0 && run.live == null) duration = actual
                position = duration
                buffered = position
                saveBookmark(completed = true)
                liveMoment = null
                if (sleepOccurrence != null) {
                    sleepOccurrence = null
                    sleptAtEnd = true
                    publish()
                    saveSnapshot()
                } else {
                    advanceAfterEnd(play = true)
                }
            }
            Outcome.STALE -> {
                forgetSource(id)
                clearFailures()
                publish()
                saveSnapshot()
            }
            Outcome.UNAVAILABLE, Outcome.OFFLINE, Outcome.AUDIO_UNAVAILABLE, Outcome.DECODER_UNAVAILABLE -> recover(id, run, outcome)
        }
    }

    private suspend fun advanceAfterEnd(play: Boolean) {
        val wrap = repeat == RepeatMode.ALL || (settings.loopQueue && entries.size > 1)
        val next = if (repeat == RepeatMode.ONE) index else nextIndex(wrap)
        if (next != null) {
            select(next, resume = next != index, play = play, completed = true)
        } else if (sleptAtEnd && play) {
            select(0, resume = false, play = true, completed = true)
        } else {
            ended = true
            publish()
            saveSnapshot()
        }
    }

    private fun nextIndex(wrap: Boolean): Int? = when {
        index < 0 -> null
        index < entries.lastIndex -> index + 1
        wrap -> 0
        else -> null
    }

    private fun forgetSource(id: String) {
        if (pinned != null || attempt?.remoteSession != null) engine.resolver.invalidate(id)
        pinned = null
        pinnedSession = null
    }

    private suspend fun recover(id: String, run: Attempt, outcome: Outcome) {
        if (outcome == Outcome.AUDIO_UNAVAILABLE || outcome == Outcome.DECODER_UNAVAILABLE) {
            // A disconnected sound card is independent of the downloaded file or signed stream.
            if (outcome == Outcome.AUDIO_UNAVAILABLE && !retriedOutput) {
                retriedOutput = true
                startDecode()
            } else giveUp(outcome)
            return
        }
        forgetSource(id)
        when {
            retries < MAX_RETRIES -> {
                retries++
                if (run.local) ignoreLocal = true
                val backend = run.resolved?.backend
                if (backend != null && (run.pcm.rejected || retries > 1) &&
                    !NavidromeId.isSong(id) && !SoundCloudId.isTrack(id) && !XId.isTrack(id)) {
                    exclusions.add(backend)
                }
                startDecode()
            }
            outcome == Outcome.UNAVAILABLE && consecutiveSkips < entries.size - 1 -> {
                val next = nextIndex(repeat == RepeatMode.ALL || (settings.loopQueue && entries.size > 1))
                if (next != null && next != index) {
                    val skips = consecutiveSkips + 1
                    select(next, resume = true, play = true)
                    consecutiveSkips = skips
                    return
                }
                giveUp(outcome)
            }
            else -> giveUp(outcome)
        }
    }

    private fun giveUp(outcome: Outcome) {
        playbackErrors.tryEmit(when (outcome) {
            Outcome.DECODER_UNAVAILABLE -> "Couldn’t start FFmpeg. Check your installation."
            Outcome.AUDIO_UNAVAILABLE -> "Couldn’t open your audio device. Check the sound output."
            Outcome.OFFLINE -> "Couldn’t connect. Check your network and try again."
            else -> "Couldn’t play this track. Try another one."
        })
        clearFailures()
        failed = true
        AppLog.w(TAG, "Playback stopped after an audio or source failure")
        publish()
        saveSnapshot()
    }

    /** Drain accepted commands, stop the decoder, then finish the last queue and statistics writes. */
    suspend fun shutdown() {
        commands.close()
        finished.await()
    }

    private companion object {
        const val TAG = "DesktopPlayer"
        const val TICK_MS = 100L
        const val MAX_RETRIES = 2
        const val FADE_MS = 8_000L
        const val DECODER_TIMEOUT_MS = 30_000L
        /** Closer to live than this, a livestream has no more than the next segment ready. */
        const val CAUGHT_UP_MS = 7_000L
    }
}
