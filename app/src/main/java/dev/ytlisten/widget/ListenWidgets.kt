package dev.ytlisten.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import dev.ytlisten.core.NavidromeId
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * Keeps every placed Listen widget showing the current track.
 *
 * The playback service [publish]es each change (and, while playing, the position every few seconds); the system
 * asks for redraws through [ListenWidgetProvider]; the app process redraws once at start ([onProcessStart]).
 * Placed widgets follow track titles, favourites and downloaded artwork. All drawing goes through one lock, and an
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
    private val renderLock = Mutex()
    private val placements = MutableStateFlow(WidgetPlacements())
    private val activeSessions = placements.activeSessions()
    internal val hasWidgets: Boolean get() = placements.value.ids.isNotEmpty()
    // The playback bridge also needs to reschedule its tick if it missed the empty placement list.
    internal val placed = activeSessions.map { it != null }

    /** What the player (or, before it reports, the saved state) says to show. Null until something does. */
    private val playerState = MutableStateFlow<WidgetState?>(null)
    /** The library's word on the shown track. */
    private val libraryMark = MutableStateFlow<WidgetLibraryMark?>(null)
    private val nextLibraryMark = MutableStateFlow<WidgetLibraryMark?>(null)
    /** Moves on when artwork finishes loading, to redraw with it. */
    private val artArrived = MutableStateFlow(0)

    @Volatile private var store: WidgetStore? = null

    // Placement changes and artwork share this lock, which is never held while waiting for artwork.
    private val placementLock = Any()
    private var art: WidgetArtwork? = null
    private var artLoad: ArtLoad? = null
    private var failedArtKey: String? = null
    private var failedArtAt = 0L

    /** What was last sent to the launcher. Guarded by [renderLock]. */
    private var lastPushed: Triple<WidgetPlacements, WidgetState, String?>? = null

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
                val session = updatePlacements(app).activeSession ?: return@launch
                renderLock.withLock {
                    if (placements.value.activeSession != session) return@withLock
                    prepare(app)
                    if (redraw) render(app, session, fromBroadcast = true)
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

    private fun updatePlacements(context: Context): WidgetPlacements = synchronized(placementLock) {
        val current = placements.value.withIds(widgetIds(context).toList())
        placements.value = current
        if (current.ids.isEmpty()) {
            cancelArtLoadExcept(null)
            art = null
        }
        current
    }

    /** Opens the cache and restores saved playback state on the first use. Must hold [renderLock]. */
    private suspend fun prepare(context: Context) {
        val cache = store ?: withContext(Dispatchers.IO) { WidgetStore(context) }.also {
            store = it
            startWatching(context)
        }
        if (playerState.value == null) {
            playerState.compareAndSet(null, restore(context, cache.saved))
        }
    }

    private fun startWatching(context: Context) {
        scope.launch {
            activeSessions.collectLatest { session ->
                libraryMark.value = null
                nextLibraryMark.value = null
                if (session == null) return@collectLatest
                coroutineScope {
                    launch { watchLibrary(context, session, libraryMark, includeArtwork = true) { it.track?.mediaId } }
                    launch {
                        watchLibrary(context, session, nextLibraryMark) { state -> state.upNextId?.takeUnless { it == state.track?.mediaId } }
                    }
                    combine(placements, playerState, libraryMark, nextLibraryMark, artArrived) { _, _, _, _, _ -> }
                        .collectLatest {
                            try {
                                renderLock.withLock { render(context, session, fromBroadcast = false) }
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
        session: Long,
        mark: MutableStateFlow<WidgetLibraryMark?>,
        includeArtwork: Boolean = false,
        trackId: (WidgetState) -> String?,
    ) {
        playerState.map { it?.let(trackId) }
            .distinctUntilChanged().collectLatest { id ->
                mark.value = null
                if (id == null) return@collectLatest
                try {
                    val engine = Engine.get(context)
                    engine.db.tracks().observe(id)
                        .widgetLibraryMarks(id, includeArtwork) {
                            withContext(Dispatchers.IO) { engine.storage.cachedArtworkFile(id) }
                        }
                        .collect { updated ->
                            synchronized(placementLock) {
                                if (placements.value.activeSession != session) return@synchronized
                                val artworkChanged = mark.value?.localArtwork != updated.localArtwork
                                mark.value = updated
                                if (artworkChanged && playerState.value?.track?.mediaId == id) {
                                    // A broadcast can be waiting for the previous artwork under renderLock.
                                    cancelArtLoadExcept(shown()?.track?.artKey)
                                }
                            }
                        }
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

    /** Must hold [renderLock]. A broadcast forces a redraw for the current placements. */
    private suspend fun render(context: Context, session: Long, fromBroadcast: Boolean) {
        val store = store ?: return
        val initial = shown() ?: return
        synchronized(placementLock) {
            if (placements.value.activeSession != session) return
            cancelArtLoadExcept(initial.track?.artKey)
            store.save(initial)
        }
        val loaded = initial.track?.let { artworkFor(context, it, session, fromBroadcast) }
        val state = shown() ?: return
        // While artwork was loading, the last widget may have been removed or replaced. A late
        // redraw must not persist a track the listener started after removing that widget.
        val targets = synchronized(placementLock) {
            val current = placements.value
            if (current.activeSession != session) return
            if (state != initial) store.save(state)
            current
        }
        val artwork = loaded?.takeIf { it.key == state.track?.artKey }
        val pushed = Triple(targets, state, artwork?.key)
        if (!fromBroadcast && pushed == lastPushed) return
        if (push(context, targets.ids.toIntArray(), state, artwork)) lastPushed = pushed
    }

    /** Cancels a pending load for an artwork source the widget has left. Must hold [placementLock]. */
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
    private suspend fun artworkFor(context: Context, track: WidgetTrack, session: Long, fromBroadcast: Boolean): WidgetArtwork? {
        val key = track.artKey
        synchronized(placementLock) {
            if (placements.value.activeSession != session) return null
            art?.takeIf { it.key == key }?.let { return it }
        }
        store?.loadArt(key)?.let { saved ->
            synchronized(placementLock) {
                if (placements.value.activeSession != session) return null
                art = saved
            }
            return saved
        }
        val load = startArtLoad(context, track, session) ?: return null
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
    private fun startArtLoad(context: Context, track: WidgetTrack, session: Long): ArtLoad? = synchronized(placementLock) {
        val key = track.artKey
        if (placements.value.activeSession != session || shown()?.track?.artKey != key) return null
        artLoad?.let { return it }
        if (failedArtKey == key && SystemClock.elapsedRealtime() - failedArtAt < ART_RETRY_MS) return null
        val result = scope.async {
            val loaded = withTimeoutOrNull(ART_TIMEOUT_MS) { WidgetArtLoader.load(context, track) }
            synchronized(placementLock) {
                coroutineContext.ensureActive()
                if (artLoad?.key != key) return@async null
                artLoad = null
                if (placements.value.activeSession != session || shown()?.track?.artKey != key) return@async null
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
                    if (placements.value.activeSession == session && shown()?.track?.artKey == key) {
                        store?.saveArt(loaded)
                    }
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

/** A new session survives conflation when all widgets are removed and quickly re-added. */
internal data class WidgetPlacements(val ids: List<Int> = emptyList(), private val generation: Long = 0L) {
    val activeSession: Long? get() = generation.takeIf { ids.isNotEmpty() }

    fun withIds(ids: List<Int>): WidgetPlacements {
        val nextGeneration = if (this.ids.isEmpty() && ids.isNotEmpty()) generation + 1 else generation
        return WidgetPlacements(ids, nextGeneration)
    }
}

internal fun Flow<WidgetPlacements>.activeSessions(): Flow<Long?> = map { it.activeSession }.distinctUntilChanged()

internal fun Flow<TrackEntity?>.widgetLibraryMarks(
    id: String,
    includeArtwork: Boolean,
    cachedArtwork: suspend () -> File?,
): Flow<WidgetLibraryMark> = flow {
    var thumbPath: String? = null
    var artwork: File? = null
    collect { row ->
        val path = row?.localThumbPath?.takeIf { includeArtwork && it.isNotBlank() }
        if (path != thumbPath) {
            thumbPath = path
            // Use the download as the signal and let Storage resolve the track's own cached cover.
            artwork = if (path != null) cachedArtwork() else null
        }
        emit(WidgetLibraryMark(id, row?.title, row?.favorite, artwork))
    }
}.distinctUntilChanged()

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
    val artwork = if (NavidromeId.isSong(track.id)) null else cached?.track?.artworkUri ?: track.thumbnailUrl
    return WidgetState(
        track = WidgetTrack(track.id, track.title, track.channelName, artwork),
        playing = false,
        progress = duration?.let { WidgetModel.sampleProgress(positionMs, it, 0L, advancing = false, speed = 1f) },
        upNext = next?.title,
        shuffle = shuffle,
        favorite = track.favorite.takeIf { saved },
        upNextId = next?.id,
    )
}
