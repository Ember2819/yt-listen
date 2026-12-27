package dev.ytlisten.data

import android.content.Context
import dev.ytlisten.core.NavidromeId
import dev.ytlisten.core.PlayerController
import dev.ytlisten.core.SoundCloudId
import dev.ytlisten.download.DownloadScheduler
import dev.ytlisten.download.hlsSegmentDirectory
import dev.ytlisten.extract.ChainSearchRepository
import dev.ytlisten.extract.FreeLyricsRepository
import dev.ytlisten.extract.InvidiousBackend
import dev.ytlisten.extract.NavidromeBackend
import dev.ytlisten.extract.NavidromeStore
import dev.ytlisten.extract.SubsonicNavidromeRepository
import dev.ytlisten.extract.NewPipeBackend
import dev.ytlisten.extract.PipedBackend
import dev.ytlisten.extract.StreamResolver
import dev.ytlisten.extract.YtDlpBackend
import dev.ytlisten.playback.MediaControllerPlayer
import dev.ytlisten.playback.PlaybackSaveSequence
import dev.ytlisten.update.GitHubUpdateManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

/**
 * Process-wide engine graph (manual DI). Shared by the UI's AppContainer, WorkManager workers and the playback
 * service so they all use the same database, caches and instance health.
 */
class Engine private constructor(context: Context) {
    val app: Context = context.applicationContext
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    internal val playbackSaves = PlaybackSaveSequence(scope)

    val db: AppDatabase by lazy { AppDatabase.build(app) }
    val settings: DataStoreSettingsRepository by lazy { DataStoreSettingsRepository(app) }
    val playbackState: PlaybackStateStore by lazy { PlaybackStateStore(app) }
    val storage: Storage by lazy { Storage(app) }

    val newPipe: NewPipeBackend by lazy { NewPipeBackend() }
    val piped: PipedBackend by lazy { PipedBackend(app, settings) }
    val invidious: InvidiousBackend by lazy { InvidiousBackend(app) }
    val ytDlp: YtDlpBackend by lazy { YtDlpBackend(app) }
    val navidromeStore: NavidromeStore by lazy {
        NavidromeStore(
            app,
            legacySongIds = { origin -> db.tracks().legacyServerSongIds(origin) },
            legacyOrigin = { id -> db.tracks().legacyServerOrigin(id) },
        )
    }
    val navidromeBackend: NavidromeBackend by lazy { NavidromeBackend(navidromeStore) }
    val navidrome: SubsonicNavidromeRepository by lazy { SubsonicNavidromeRepository(navidromeStore) }
    val lyrics by lazy { FreeLyricsRepository(navidromeStore) }
    val resolver: StreamResolver by lazy { StreamResolver(settings, newPipe, piped, invidious, ytDlp, navidrome = navidromeBackend, onChapters = chapters::remember) }
    val chapters: ChapterStore by lazy { ChapterStore(storage::chaptersFile) { id -> resolver.resolve(id, lastResort = false).chapters } }
    val search: ChainSearchRepository by lazy { ChainSearchRepository(newPipe, piped, invidious, resolver) }

    val downloads: DownloadScheduler by lazy { DownloadScheduler(app, settings) }
    val library: RoomLibraryRepository by lazy { RoomLibraryRepository(this) }
    val player: PlayerController by lazy { MediaControllerPlayer(app, library) }
    val updates: GitHubUpdateManager by lazy { GitHubUpdateManager(app, settings, scope) }

    companion object {
        @Volatile private var instance: Engine? = null

        fun get(context: Context): Engine =
            instance ?: synchronized(this) { instance ?: Engine(context).also { instance = it } }
    }
}

/** On-disk layout under the app's private files dir. */
class Storage internal constructor(filesDir: File) {
    constructor(context: Context) : this(context.filesDir)

    val audioDir: File = File(filesDir, "audio")
    val thumbDir: File = File(filesDir, "thumbs")

    fun audioFile(id: String, ext: String) = File(audioDir, "$id.$ext")
    fun chaptersFile(id: String) = File(File(audioDir.parentFile, "chapters"), "$id.json")
    fun partFile(id: String) = File(audioDir, "$id.part")
    fun partMetaFile(id: String) = File(audioDir, "$id.part.json")
    fun thumbFile(id: String) = File(thumbDir, "$id.jpg")

    fun squareThumbFile(id: String): File {
        val legacyStem = "${id}_sq"
        // A provider that accepts the legacy stem can also use its file as another track's wide cover.
        // A .sq suffix is outside the supported track ID formats.
        return if (isSoundCloudOrNavidrome(legacyStem)) File(thumbDir, "$id.sq.jpg")
        else File(thumbDir, "$legacyStem.jpg")
    }

    /** Finds local artwork for playback and widgets. Older covers can still use their wide image offline. */
    internal fun cachedArtworkFile(id: String): File? {
        val square = squareThumbFile(id)
        if (square.isFile && square.length() > 0L) return square
        if (!isSoundCloudOrNavidrome(id)) return null
        val wide = thumbFile(id)
        if (!wide.isFile || wide.length() == 0L) return null
        // A lone song_sq.jpg may be the old square for song. Only fall back to it for song_sq
        // when the old cache also contains the matching second half of that track's pair.
        if (id.endsWith("_sq") && isSoundCloudOrNavidrome(id.dropLast(3)) &&
            !File(thumbDir, "${id}_sq.jpg").isFile
        ) return null
        return wide
    }

    private fun isSoundCloudOrNavidrome(id: String) = SoundCloudId.isTrack(id) || NavidromeId.isSong(id)

    /** Deletes the audio (any extension), partial download and thumbnails of [id]. Call off the main thread. */
    fun deleteAll(id: String) {
        deleteAudio(id)
        thumbFile(id).delete()
        squareThumbFile(id).delete()
    }

    /** Audio + partial files only; thumbnails stay so the library still looks right. */
    fun deleteAudio(id: String) {
        removeAudioFiles(id)
        chaptersFile(id).delete()
    }

    /** One directory scan covers old formats, range metadata and yt-dlp temporary files. */
    internal fun removeAudioFiles(id: String, keep: File? = null) {
        hlsSegmentDirectory(partFile(id)).deleteRecursively()
        val prefix = "$id."
        val names = audioDir.list()
        if (names == null) {
            // Directly address the known partials if the directory can't be enumerated.
            partFile(id).takeUnless { it == keep }?.delete()
            partMetaFile(id).takeUnless { it == keep }?.delete()
            return
        }
        for (name in names) {
            if (name.startsWith(prefix) && name != keep?.name) File(audioDir, name).delete()
        }
    }

    fun deletePartial(id: String) {
        partFile(id).delete()
        partMetaFile(id).delete()
        hlsSegmentDirectory(partFile(id)).deleteRecursively()
        val prefix = "$id.ytdlp"
        audioDir.list()?.forEach { name -> if (name.startsWith(prefix)) File(audioDir, name).delete() }
    }
}
