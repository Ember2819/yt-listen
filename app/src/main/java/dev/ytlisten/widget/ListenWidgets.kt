package dev.ytlisten.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import dev.ytlisten.data.Engine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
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
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Keeps every placed Listen widget showing the current track.
 *
 * The playback service [publish]es each change (and, while playing, the position every few seconds); the system
 * asks for redraws through [ListenWidgetProvider]; the app process redraws once at start ([onProcessStart]).
 * Whether the track is a favourite comes from the library, watched for as long as the process lives, so a change
 * made in the app shows here too. All drawing goes through one lock and always uses the newest state, so a slow
 * artwork load can never put an older state back on screen. Artwork loads on its own, apart from drawing, so the
 * frequent position redraws never cut a load short.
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

    /** What the player (or, before it reports, the saved state) says to show. Null until something does. */
    private val playerState = MutableStateFlow<WidgetState?>(null)
    /** The library's word on the shown track. */
    private val libraryMark = MutableStateFlow<LibraryMark?>(null)
    /** Moves on when artwork finishes loading, to redraw with it. */
    private val artArrived = MutableStateFlow(0)

    @Volatile private var started = false
    @Volatile private var store: WidgetStore? = null

    // Artwork. Guarded by [artLock], which is never held across a suspension.
    private val artLock = Any()
    private var art: WidgetArtwork? = null
    private var artLoad: ArtLoad? = null
    private var failedArtKey: String? = null
    private var failedArtAt = 0L

    /** What was last sent to the launcher. Guarded by [lock]. */
    private var lastPushed: Pair<WidgetState, String?>? = null

    /** Called by the playback service whenever what it plays changes. Cheap; safe on any thread. */
    fun publish(context: Context, state: WidgetState) {
        start(context)
        playerState.value = state
    }

    /**
     * How long [mediaId]'s track was when the widget last showed it, if it did. For the playback service, whose
     * player knows no duration for a track it hasn't prepared yet.
     */
    internal fun rememberedDurationMs(context: Context, mediaId: String): Long? {
        playerState.value?.takeIf { it.track?.mediaId == mediaId }?.progress?.durationMs?.let { return it }
        start(context)
        return store?.durationOf(mediaId)
    }

    /** Whether any Listen widget is on a home screen. Asks the system, so don't call it in a tight loop. */
    fun hasWidgets(context: Context): Boolean = widgetIds(context.applicationContext).isNotEmpty()

    /**
     * Redraws placed widgets from the saved state when the process starts: this restores button actions after
     * the app was force-stopped, and clears a "pause" button left over from a process that died while playing.
     */
    fun onProcessStart(context: Context) {
        val app = context.applicationContext
        scope.launch {
            if (widgetIds(app).isEmpty()) return@launch
            start(app)
            seed(app)
        }
    }

    /** Redraws now (the system asked). [done] runs when the widgets have been updated. */
    internal fun refresh(context: Context, done: () -> Unit) {
        val app = context.applicationContext
        start(app)
        scope.launch {
            try {
                seed(app)
                lock.withLock { shown()?.let { render(app, it, fromBroadcast = true) } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "Widget refresh failed", e)
            } finally {
                done()
            }
        }
    }

    private fun start(context: Context) {
        if (started) return
        synchronized(this) {
            if (started) return
            val app = context.applicationContext
            store = WidgetStore(app)
            // Draw whenever the player, the library or the artwork has news.
            scope.launch {
                combine(playerState, libraryMark, artArrived) { _, _, _ -> }.collectLatest {
                    try {
                        // Read inside the lock: a refresh may have run meanwhile, and only the newest state counts.
                        lock.withLock { shown()?.let { render(app, it, fromBroadcast = false) } }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        Log.w(TAG, "Widget update failed", e)
                    }
                }
            }
            // Follow the shown track in the library: saved or not, favourite or not.
            scope.launch {
                playerState.map { it?.track?.mediaId }.distinctUntilChanged().collectLatest { id ->
                    if (id == null) return@collectLatest
                    try {
                        Engine.get(app).library.track(id)
                            .map { LibraryMark(id, it?.favorite) }
                            .distinctUntilChanged()
                            .collect { libraryMark.value = it }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        Log.w(TAG, "Couldn't follow the widget's track in the library", e)
                    }
                }
            }
            started = true
        }
    }

    /** The player's state with the library's word on whether its track is a favourite. */
    private fun shown(): WidgetState? {
        val state = playerState.value ?: return null
        val id = state.track?.mediaId ?: return state.copy(favorite = null)
        val mark = libraryMark.value
        return if (mark != null && mark.id == id) state.copy(favorite = mark.favorite) else state
    }

    /**
     * Fills in what to show when nothing has been published in this process yet: the saved widget state (never
     * as playing, since nothing plays yet), else the last queue's current track, for a widget placed before
     * anything played with it around.
     */
    private suspend fun seed(context: Context) {
        if (playerState.value != null) return
        val saved = store?.load() ?: WidgetState.EMPTY
        val state = if (saved.track != null) withKnownPosition(context, saved.stopped()) else WidgetState(lastQueuedTrack(context), playing = false)
        playerState.compareAndSet(null, state)
    }

    /**
     * A state saved while its track played has no position. The playback service saves its own every few seconds
     * (and plays on from there), so use that one when it's for the same track.
     */
    private suspend fun withKnownPosition(context: Context, state: WidgetState): WidgetState {
        val p = state.progress ?: return state
        if (p.positionMs >= 0L) return state
        val resumeAt = try {
            Engine.get(context).playbackState.load()
                ?.takeIf { it.queueIds.getOrNull(it.index) == state.track?.mediaId }
                ?.positionMs
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "Couldn't read the saved playback position for the widget", e)
            null
        }
        return state.copy(progress = p.copy(positionMs = (resumeAt ?: 0L).coerceIn(0L, p.durationMs)))
    }

    private suspend fun lastQueuedTrack(context: Context): WidgetTrack? = try {
        val engine = Engine.get(context)
        val snap = engine.playbackState.load()
        val id = snap?.queueIds?.getOrNull(snap.index)
        id?.let { engine.library.getEntity(it) }?.let { WidgetTrack(it.id, it.title, it.channelName, it.thumbnailUrl) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Log.w(TAG, "Couldn't read the last queue for the widget", e)
        null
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
    private suspend fun render(context: Context, state: WidgetState, fromBroadcast: Boolean) {
        val store = store ?: return
        store.save(state)
        val ids = widgetIds(context)
        if (ids.isEmpty()) return
        val artwork = state.track?.let { artworkFor(context, it, fromBroadcast) }
        val pushed = state to artwork?.key
        if (!fromBroadcast && pushed == lastPushed) return
        push(context, ids, state, artwork)
        lastPushed = pushed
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
        artLoad?.let { running ->
            if (running.key == key) return running
            running.result.cancel()
        }
        if (failedArtKey == key && SystemClock.elapsedRealtime() - failedArtAt < ART_RETRY_MS) return null
        val result = scope.async {
            val loaded = withTimeoutOrNull(ART_TIMEOUT_MS) { WidgetArtLoader.load(context, track) }
            synchronized(artLock) {
                if (artLoad?.key == key) artLoad = null
                if (loaded != null) {
                    art = loaded
                    if (failedArtKey == key) failedArtKey = null
                } else {
                    failedArtKey = key
                    failedArtAt = SystemClock.elapsedRealtime()
                }
            }
            if (loaded != null) {
                store?.saveArt(loaded)
                artArrived.update { it + 1 }
            }
            loaded
        }
        ArtLoad(key, SystemClock.elapsedRealtime(), result).also { artLoad = it }
    }

    private fun push(context: Context, ids: IntArray, state: WidgetState, art: WidgetArtwork?) {
        val manager = AppWidgetManager.getInstance(context) ?: return
        try {
            update(context, manager, ids, state, art)
        } catch (e: Exception) {
            // Most likely the artwork made the update too large for this launcher: retry without it.
            Log.w(TAG, "Widget update failed${if (art != null) "; retrying without artwork" else ""}", e)
            if (art != null) runCatching { update(context, manager, ids, state, null) }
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

    /** [favorite] is null when the track isn't in the library. */
    private data class LibraryMark(val id: String, val favorite: Boolean?)

    private class ArtLoad(val key: String, val startedAt: Long, val result: Deferred<WidgetArtwork?>)
}
