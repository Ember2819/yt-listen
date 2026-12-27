package dev.ytlisten.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import dev.ytlisten.core.RepeatMode
import dev.ytlisten.data.Engine
import dev.ytlisten.data.PlaybackSnapshot
import dev.ytlisten.data.TrackEntity
import dev.ytlisten.data.restoredTracks
import dev.ytlisten.playback.QueueStart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Keeps every placed Listen widget showing the current track.
 *
 * The playback service [publish]es each change (and, while playing, the position every few seconds); the system
 * asks for redraws through [ListenWidgetProvider]; the app process redraws once at start ([onProcessStart]).
 * Placed widgets follow track titles and favourites in the library. All drawing goes through one lock, and an
 * artwork load can finish independently of the draw that started it.
 */
object ListenWidgets {
    private const val TAG = "ListenWidget"
    /** How long a new track may wait for its artwork before it's shown with a placeholder first. */
    private const val ART_GRACE_MS = 350L
    private const val ART_TIMEOUT_MS = 8_000L
    /** Redraws asked for by a broadcast must finish well inside the receiver's time limit. */
    private const val BROADCAST_ART_WAIT_MS = 3_000L
    private const val ART_RETRY_MS = 60_000L

    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Mutex()
    private val ids = MutableStateFlow(emptyList<Int>())
    internal val hasWidgets: Boolean get() = ids.value.isNotEmpty()
    internal val placed = ids.map { it.isNotEmpty() }.distinctUntilChanged()

    /** What the player (or, before it reports, the saved state) says to show. Null until something does. */
    private val playerState = MutableStateFlow<WidgetState?>(null)
    /** The library's word on the shown track. */
    private val libraryMark = MutableStateFlow<WidgetLibraryMark?>(null)
    private val nextLibraryMark = MutableStateFlow<WidgetLibraryMark?>(null)
    /** Moves on when artwork finishes loading, to redraw with it. */
    private val artArrived = MutableStateFlow(0)

    @Volatile private var store: WidgetStore? = null

    // Artwork. Guarded by [artLock], which is never held across a suspension.
    private val artLock = Any()
    private var art: WidgetArtwork? = null
    private var artLoad: ArtLoad? = null
    private var failedArtKey: String? = null
    private var failedArtAt = 0L

    /** What was last sent to the launcher. Guarded by [lock]. */
    private var lastPushed: Pair<WidgetState, String?>? = null

    /** Called by the playback service whenever what it plays changes, even before a widget is placed. */
    internal fun publish(state: WidgetState) {
        playerState.value = state
    }

    /**
     * How long [mediaId]'s track was when the widget last showed it, if it did. For the playback service, whose
     * player knows no duration for a track it hasn't prepared yet.
     */
    internal fun rememberedDurationMs(mediaId: String): Long? {
        playerState.value?.takeIf { it.track?.mediaId == mediaId }?.progress?.durationMs?.let { return it }
        return store?.durationOf(mediaId)
    }

    /**
     * Redraws placed widgets from the saved state when the process starts: this restores button actions after
     * the app was force-stopped, and clears a "pause" button left over from a process that died while playing.
     */
    fun onProcessStart(context: Context) = onPlacementsChanged(context)

    internal fun onPlacementsChanged(context: Context) = refreshPlacements(context, redraw = false)

    /** Redraws now (the system asked). [done] runs when the widgets have been updated. */
    internal fun refresh(context: Context, done: () -> Unit) = refreshPlacements(context, redraw = true, done = done)

    private fun refreshPlacements(context: Context, redraw: Boolean, done: () -> Unit = {}) {
        val app = context.applicationContext
        scope.launch {
            try {
                lock.withLock {
                    prepare(app)
                    if (redraw) render(app, fromBroadcast = true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "Widget refresh failed", e)
            } finally {
                done()
            }
        }
    }

    /** Refreshes the launcher IDs on widget broadcasts and once on process start. Must hold [lock]. */
    private suspend fun prepare(context: Context) {
        val currentIds = widgetIds(context).toList()
        if (currentIds.isEmpty()) {
            ids.value = currentIds
            lastPushed = null
            libraryMark.value = null
            nextLibraryMark.value = null
            synchronized(artLock) {
                cancelArtLoadExcept(null)
                art = null
            }
            return
        }
        val cache = store ?: withContext(Dispatchers.IO) { WidgetStore(context) }.also {
            store = it
            startWatching(context)
        }
        ids.value = currentIds
        if (playerState.value == null) {
            playerState.compareAndSet(null, restore(context, cache.saved))
        }
    }

    private fun startWatching(context: Context) {
        scope.launch {
            placed.collectLatest { placed ->
                if (!placed) return@collectLatest
                coroutineScope {
                    launch { watchLibrary(context, libraryMark) { it.track?.mediaId } }
                    launch {
                        watchLibrary(context, nextLibraryMark) { state -> state.upNextId?.takeUnless { it == state.track?.mediaId } }
                    }
                    combine(ids, playerState, libraryMark, nextLibraryMark, artArrived) { _, _, _, _, _ -> }
                        .collectLatest {
                            try {
                                lock.withLock { render(context, fromBroadcast = false) }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Throwable) {
                                Log.w(TAG, "Widget update failed", e)
                            }
                        }
                }
            }
        }
    }

    private suspend fun watchLibrary(
        context: Context,
        mark: MutableStateFlow<WidgetLibraryMark?>,
        trackId: (WidgetState) -> String?,
    ) {
        playerState.map { it?.let(trackId) }
            .distinctUntilChanged().collectLatest { id ->
                mark.value = null
                if (id == null) return@collectLatest
                try {
                    Engine.get(context).library.track(id)
                        .map { WidgetLibraryMark(id, it?.title, it?.favorite) }
                        .distinctUntilChanged()
                        .collect { mark.value = it }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.w(TAG, "Couldn't follow the widget's track in the library", e)
                }
            }
    }

    private fun shown(): WidgetState? = playerState.value?.withLibrary(libraryMark.value, nextLibraryMark.value)

    /** The saved playback queue may have changed while no widget was placed. */
    private suspend fun restore(context: Context, saved: WidgetState): WidgetState {
        val restored = try {
            val engine = Engine.get(context)
            engine.playbackState.load()?.let { snap ->
                saved.restoreFromQueue(snap, engine.library::getEntity, engine.library::getEntities)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't read the last queue for the widget", e)
            null
        }
        return restored ?: saved.copy(progress = saved.progress?.let { it.copy(positionMs = it.positionMs.coerceAtLeast(0L)) })
    }

    private fun widgetIds(context: Context): IntArray = try {
        AppWidgetManager.getInstance(context)
            ?.getAppWidgetIds(ComponentName(context, ListenWidgetProvider::class.java))
            ?: IntArray(0)
    } catch (e: Exception) {
        // Devices without home screen widgets (some TVs and cars) have no widget service.
        IntArray(0)
    }

    /** Must hold [lock]. A broadcast's redraw always reaches the launcher, even when nothing changed. */
    private suspend fun render(context: Context, fromBroadcast: Boolean) {
        val targets = ids.value
        if (targets.isEmpty()) return
        val store = store ?: return
        val initial = shown() ?: return
        store.save(initial)
        synchronized(artLock) { cancelArtLoadExcept(initial.track?.artKey) }
        val loaded = initial.track?.let { artworkFor(context, it, fromBroadcast) }
        val state = shown() ?: return
        if (state != initial) store.save(state)
        val artwork = loaded?.takeIf { it.key == state.track?.artKey }
        val pushed = state to artwork?.key
        if (!fromBroadcast && pushed == lastPushed) return
        if (push(context, targets.toIntArray(), state, artwork)) lastPushed = pushed
    }

    /** Cancels a pending load for a track the widget has left. Must hold [artLock]. */
    private fun cancelArtLoadExcept(key: String?) {
        val loading = artLoad ?: return
        if (loading.key == key) return
        loading.result.cancel()
        artLoad = null
    }

    /**
     * [track]'s artwork if it's at hand. Otherwise starts loading it and waits a little: a new track's grace
     * period, or longer for a broadcast, which gets no second chance to draw. A load that arrives later
     * redraws through [artArrived].
     */
    private suspend fun artworkFor(context: Context, track: WidgetTrack, fromBroadcast: Boolean): WidgetArtwork? {
        val key = track.artKey
        synchronized(artLock) { art?.takeIf { it.key == key }?.let { return it } }
        store?.loadArt(key)?.let { saved ->
            synchronized(artLock) { art = saved }
            return saved
        }
        val load = startArtLoad(context, track) ?: return null
        val wait = if (fromBroadcast) BROADCAST_ART_WAIT_MS else ART_GRACE_MS - (SystemClock.elapsedRealtime() - load.startedAt)
        if (wait <= 0L) return null
        return try {
            withTimeoutOrNull(wait) { load.result.await() }
        } catch (e: CancellationException) {
            // The load was called off (a newer track's took its place). Only rethrow if this redraw was.
            currentCoroutineContext().ensureActive()
            null
        }
    }

    /** The load of [track]'s artwork, started if need be; null while a recent failure is being waited out. */
    private fun startArtLoad(context: Context, track: WidgetTrack): ArtLoad? = synchronized(artLock) {
        val key = track.artKey
        artLoad?.let { return it }
        if (failedArtKey == key && SystemClock.elapsedRealtime() - failedArtAt < ART_RETRY_MS) return null
        val result = scope.async {
            val loaded = withTimeoutOrNull(ART_TIMEOUT_MS) { WidgetArtLoader.load(context, track) }
            synchronized(artLock) {
                coroutineContext.ensureActive()
                if (artLoad?.key != key) return@async null
                artLoad = null
                if (loaded != null) {
                    art = loaded
                    if (failedArtKey == key) failedArtKey = null
                } else {
                    failedArtKey = key
                    failedArtAt = SystemClock.elapsedRealtime()
                }
            }
            if (loaded != null) {
                artArrived.update { it + 1 }
                withContext(Dispatchers.IO) {
                    if (hasWidgets && playerState.value?.track?.artKey == key) store?.saveArt(loaded)
                }
            }
            loaded
        }
        ArtLoad(key, SystemClock.elapsedRealtime(), result).also { artLoad = it }
    }

    private fun push(context: Context, ids: IntArray, state: WidgetState, art: WidgetArtwork?): Boolean {
        val manager = AppWidgetManager.getInstance(context) ?: return false
        return try {
            update(context, manager, ids, state, art)
            true
        } catch (e: Exception) {
            // Most likely the artwork made the update too large for this launcher: retry without it.
            Log.w(TAG, "Widget update failed${if (art != null) "; retrying without artwork" else ""}", e)
            art != null && runCatching { update(context, manager, ids, state, null) }.isSuccess
        }
    }

    private fun update(context: Context, manager: AppWidgetManager, ids: IntArray, state: WidgetState, art: WidgetArtwork?) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            manager.updateAppWidget(ids, WidgetRenderer.responsive(context, state, art))
        } else {
            for (id in ids) {
                manager.updateAppWidget(id, WidgetRenderer.forOptions(context, manager.getAppWidgetOptions(id), state, art))
            }
        }
    }

    private class ArtLoad(val key: String, val startedAt: Long, val result: Deferred<WidgetArtwork?>)
}

internal suspend fun WidgetState.restoreFromQueue(
    snapshot: PlaybackSnapshot,
    find: suspend (String) -> TrackEntity?,
    findAll: suspend (List<String>) -> List<TrackEntity>,
): WidgetState {
    val id = snapshot.queueIds.getOrNull(snapshot.index) ?: return WidgetState.EMPTY
    val wrap = snapshot.repeat == RepeatMode.ALL
    val nextId = snapshot.queueIds.getOrNull(snapshot.index + 1) ?: snapshot.queueIds.first().takeIf { wrap }
    val currentRow = find(id)
    val current = currentRow ?: snapshot.streams[id]?.asTrack(id)
    val next = nextId?.let { if (it == id) current else find(it) ?: snapshot.streams[it]?.asTrack(it) }
    if (current != null && (nextId == null || next != null)) {
        return restoreTrack(current, snapshot.positionMs, next, snapshot.shuffle, currentRow != null)
    }
    // Match the service's starting point when tracks have been removed from the library.
    val rows = findAll(snapshot.queueIds)
    val remaining = snapshot.restoredTracks(rows)
    if (remaining.isEmpty()) return WidgetState.EMPTY
    val start = QueueStart.after(snapshot.queueIds, snapshot.index, snapshot.positionMs, remaining.mapTo(HashSet()) { it.id })
    val track = remaining[start.index]
    val following = remaining.getOrNull(start.index + 1) ?: remaining.first().takeIf { wrap }
    return restoreTrack(track, start.positionMs, following, snapshot.shuffle, rows.any { it.id == track.id })
}

private fun WidgetState.restoreTrack(
    track: TrackEntity,
    positionMs: Long,
    next: TrackEntity?,
    shuffle: Boolean,
    saved: Boolean,
): WidgetState {
    val cached = takeIf { it.track?.mediaId == track.id }
    val duration = cached?.progress?.durationMs ?: track.durationSec.takeIf { it > 0L }?.times(1_000L)
    return WidgetState(
        track = WidgetTrack(track.id, track.title, track.channelName, cached?.track?.artworkUri ?: track.thumbnailUrl),
        playing = false,
        progress = duration?.let { WidgetModel.sampleProgress(positionMs, it, 0L, advancing = false, speed = 1f) },
        upNext = next?.title,
        shuffle = shuffle,
        favorite = track.favorite.takeIf { saved },
        upNextId = next?.id,
    )
}
