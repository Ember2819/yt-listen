package dev.ytlisten.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.ytlisten.core.AudioQuality
import dev.ytlisten.core.ColorPalette
import dev.ytlisten.core.QueuePlaylistEntry
import dev.ytlisten.core.RepeatMode
import dev.ytlisten.core.Settings
import dev.ytlisten.core.SettingsRepository
import dev.ytlisten.core.ThemeMode
import dev.ytlisten.core.WallpaperStyle
import dev.ytlisten.core.playlistVideos
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Reads a key without trusting its stored type: a value written by another app version under the same
 * name but a different type reads as missing instead of throwing ClassCastException.
 */
internal inline fun <reified T> Preferences.safe(key: Preferences.Key<T>): T? {
    // Preferences keys compare by name. Check the runtime type before the caller tries to unbox a value.
    val stored: Any? = this[key]
    return stored as? T
}

internal fun readWallpaperBlur(amount: Float?, previous: String?): Float =
    amount?.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: when (previous) {
        "SOFT" -> 0.09f
        "STRONG" -> 0.65f
        else -> Settings().wallpaperBlur
    }

internal fun readPinnedPlaylistIds(value: String?): List<Long> = value.orEmpty().splitToSequence(',')
    .mapNotNull { it.trim().toLongOrNull()?.takeIf { id -> id > 0 } }
    .distinct()
    .toList()

class DataStoreSettingsRepository internal constructor(private val store: DataStore<Preferences>) : SettingsRepository {

    /**
     * Key names are persisted: never rename or reuse one for a different type. Unknown keys (from a
     * newer or older version) are ignored on read and left untouched on write.
     */
    private object K {
        val wifiOnly = booleanPreferencesKey("download_wifi_only")
        val quality = stringPreferencesKey("audio_quality")
        val dither = floatPreferencesKey("dither_intensity")
        val ditherAccents = booleanPreferencesKey("dither_accents")
        val themeMode = stringPreferencesKey("theme_mode")
        val visualizer = booleanPreferencesKey("player_visualizer")
        val legacyBlur = stringPreferencesKey("wallpaper_blur")
        val blur = floatPreferencesKey("wallpaper_blur_amount")
        val wallpaperStyle = stringPreferencesKey("wallpaper_style")
        val palette = stringPreferencesKey("color_palette")
        val skipSilence = booleanPreferencesKey("skip_silence")
        val normalize = booleanPreferencesKey("normalize_volume")
        val loopQueue = booleanPreferencesKey("loop_queue")
        val hapticBass = booleanPreferencesKey("haptic_bass")
        val ytDlp = booleanPreferencesKey("enable_ytdlp")
        val piped = stringPreferencesKey("piped_instance")
        val updateRepo = stringPreferencesKey("update_repo")
        val autoCheckUpdates = booleanPreferencesKey("auto_check_updates")
        val includePrereleases = booleanPreferencesKey("include_prereleases")
        val playlistPins = stringPreferencesKey("pinned_playlist_ids")
    }

    private fun read(p: Preferences): Settings {
        val d = Settings()
        return Settings(
            downloadOnWifiOnly = p.safe(K.wifiOnly) ?: d.downloadOnWifiOnly,
            audioQuality = p.safe(K.quality)?.let { runCatching { AudioQuality.valueOf(it) }.getOrNull() } ?: d.audioQuality,
            ditherIntensity = p.safe(K.dither)?.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: d.ditherIntensity,
            ditherAccents = p.safe(K.ditherAccents) ?: d.ditherAccents,
            themeMode = p.safe(K.themeMode)?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: d.themeMode,
            visualizer = p.safe(K.visualizer) ?: d.visualizer,
            wallpaperBlur = readWallpaperBlur(p.safe(K.blur), p.safe(K.legacyBlur)),
            wallpaperStyle = p.safe(K.wallpaperStyle)?.let { name -> WallpaperStyle.entries.firstOrNull { it.name == name } }
                ?: d.wallpaperStyle,
            palette = p.safe(K.palette)?.let { runCatching { ColorPalette.valueOf(it) }.getOrNull() } ?: d.palette,
            skipSilence = p.safe(K.skipSilence) ?: d.skipSilence,
            normalizeVolume = p.safe(K.normalize) ?: d.normalizeVolume,
            loopQueue = p.safe(K.loopQueue) ?: d.loopQueue,
            hapticBass = p.safe(K.hapticBass) ?: d.hapticBass,
            enableYtDlpFallback = p.safe(K.ytDlp) ?: d.enableYtDlpFallback,
            pipedInstance = p.safe(K.piped)?.takeIf { it.isNotBlank() },
            updateRepo = p.safe(K.updateRepo)?.takeIf { it.isNotBlank() },
            autoCheckUpdates = p.safe(K.autoCheckUpdates) ?: d.autoCheckUpdates,
            includePrereleases = p.safe(K.includePrereleases) ?: d.includePrereleases,
            pinnedPlaylistIds = readPinnedPlaylistIds(p.safe(K.playlistPins)),
        )
    }

    override val settings: Flow<Settings> = store.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map(::read)
        .distinctUntilChanged()

    override suspend fun update(transform: (Settings) -> Settings) {
        store.edit { p ->
            val n = transform(read(p))
            p[K.wifiOnly] = n.downloadOnWifiOnly
            p[K.quality] = n.audioQuality.name
            p[K.dither] = n.ditherIntensity
            p[K.ditherAccents] = n.ditherAccents
            p[K.themeMode] = n.themeMode.name
            p[K.palette] = n.palette.name
            p[K.visualizer] = n.visualizer
            p[K.blur] = n.wallpaperBlur
            p[K.wallpaperStyle] = n.wallpaperStyle.name
            p[K.skipSilence] = n.skipSilence
            p[K.normalize] = n.normalizeVolume
            p[K.loopQueue] = n.loopQueue
            p[K.hapticBass] = n.hapticBass
            p[K.ytDlp] = n.enableYtDlpFallback
            p.putOrRemove(K.piped, n.pipedInstance?.trim())
            p.putOrRemove(K.updateRepo, n.updateRepo?.trim())
            p[K.autoCheckUpdates] = n.autoCheckUpdates
            p[K.includePrereleases] = n.includePrereleases
            p.putOrRemove(K.playlistPins, n.pinnedPlaylistIds.joinToString(","))
        }
    }

    private fun MutablePreferences.putOrRemove(key: Preferences.Key<String>, value: String?) {
        if (value.isNullOrEmpty()) remove(key) else set(key, value)
    }
}

/** Snapshot of the player queue, persisted so playback can be restored after process death. */
data class PlaybackSnapshot(
    val queueIds: List<String>,
    val index: Int,
    val positionMs: Long,
    val shuffle: Boolean,
    val repeat: RepeatMode,
    val speed: Float,
    val originalOrder: List<String>? = null,
    val originalOrderIndices: List<Int>? = null,
    val streams: Map<String, QueuedStream> = emptyMap(),
)

class PlaybackStateStore internal constructor(private val store: DataStore<Preferences>) {

    // Publish the in-memory cutoff only after its matching edit succeeds. Saves must see both together.
    private val writes = Mutex()
    private val removedThrough = mutableMapOf<String, Long>()
    private var removalRevision = 0L

    private object K {
        val queue = stringPreferencesKey("queue")
        val streams = stringPreferencesKey("queue_streams")
        val originalOrder = stringPreferencesKey("original_order")
        val originalOrderIndices = stringPreferencesKey("original_order_indices")
        val index = intPreferencesKey("index")
        val position = longPreferencesKey("position")
        val shuffle = booleanPreferencesKey("shuffle")
        val repeat = stringPreferencesKey("repeat")
        val speed = floatPreferencesKey("speed")
    }

    suspend fun load(): PlaybackSnapshot? = try {
        val p = store.data.first()
        val ids = p.safe(K.queue)?.split(',')?.filter { it.isNotBlank() } ?: emptyList()
        PlaybackSnapshot(
            queueIds = ids,
            streams = decodeStreams(p.safe(K.streams)),
            index = (p.safe(K.index) ?: 0).coerceIn(0, (ids.size - 1).coerceAtLeast(0)),
            positionMs = p.safe(K.position)?.coerceAtLeast(0) ?: 0,
            shuffle = p.safe(K.shuffle) ?: false,
            repeat = p.safe(K.repeat)?.let { runCatching { RepeatMode.valueOf(it) }.getOrNull() } ?: RepeatMode.OFF,
            speed = p.safe(K.speed)?.takeIf { it.isFinite() }?.coerceIn(0.25f, 3f) ?: 1f,
            originalOrder = p.safe(K.originalOrder)?.split(',')?.filter { it.isNotBlank() },
            originalOrderIndices = p.safe(K.originalOrderIndices)?.let { value ->
                if (value.isEmpty()) emptyList()
                else value.split(',').map { it.toIntOrNull() ?: return@let null }
            },
        )
    } catch (_: IOException) {
        null
    }

    /** Wait for pending deletions and retry if a row disappeared during a multi-batch Room lookup. */
    internal suspend fun <T> loadForRestore(resolve: suspend (PlaybackSnapshot) -> T): Pair<PlaybackSnapshot, T>? {
        while (true) {
            val revision = writes.withLock { removalRevision }
            val snapshot = load() ?: return null
            val items = resolve(snapshot)
            if (writes.withLock { revision == removalRevision }) return snapshot to items
        }
    }

    /** Keep the fallback edit and the row deletion on the same side of every restore. */
    internal suspend fun forgetStream(
        id: String,
        latestOccurrence: () -> Long,
        deleteRow: suspend () -> Unit = {},
    ) = withStreamRemovals(latestOccurrence) { forget ->
        forget(setOf(id))
        deleteRow()
    }

    /**
     * A sync computes deletions against a fresh snapshot inside a Room transaction.
     * Serialize that decision and the fallback edit with queue saves and restores.
     * Publish the occurrence cutoff only after the row transaction has committed.
     */
    internal suspend fun withStreamRemovals(
        latestOccurrence: () -> Long,
        deleteRows: suspend (forget: suspend (Set<String>) -> Unit) -> Unit,
    ): Unit = writes.withLock {
        val removed = mutableSetOf<String>()
        deleteRows { ids ->
            if (ids.isNotEmpty()) {
                store.edit { p ->
                    val encoded = p.safe(K.streams) ?: return@edit
                    val streams = decodeStreams(encoded)
                    if (streams.keys.none { it in ids }) return@edit
                    val remaining = streams - ids
                    if (remaining.isEmpty()) p.remove(K.streams)
                    else p[K.streams] = encodeStreams(remaining)
                }
                removed.addAll(ids)
            }
        }
        if (removed.isNotEmpty()) {
            val through = latestOccurrence()
            if (through > 0) removed.forEach { removedThrough[it] = through }
            removalRevision++
        }
    }

    internal suspend fun playlistVideos(entries: List<QueuePlaylistEntry>) = writes.withLock {
        entries.playlistVideos(removedThrough)
    }

    suspend fun save(snapshot: PlaybackSnapshot, occurrences: LongArray = longArrayOf()): Unit = writes.withLock {
        try {
            store.edit { p ->
                val s = snapshot.withoutRemovedStreams(occurrences, removedThrough)
                p[K.queue] = s.queueIds.joinToString(",")
                if (s.streams.isNotEmpty()) p[K.streams] = encodeStreams(s.streams)
                else p.remove(K.streams)
                if (s.originalOrder != null) p[K.originalOrder] = s.originalOrder.joinToString(",")
                else p.remove(K.originalOrder)
                if (s.originalOrderIndices != null) p[K.originalOrderIndices] = s.originalOrderIndices.joinToString(",")
                else p.remove(K.originalOrderIndices)
                p[K.index] = s.index
                p[K.position] = s.positionMs
                p[K.shuffle] = s.shuffle
                p[K.repeat] = s.repeat.name
                p[K.speed] = s.speed
            }
        } catch (_: IOException) {
        }
    }
}
