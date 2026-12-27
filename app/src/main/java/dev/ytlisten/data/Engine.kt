package dev.ytlisten.data

import android.content.Context
import dev.ytlisten.core.PlayerController
import dev.ytlisten.download.DownloadScheduler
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

    val db: AppDatabase by lazy { AppDatabase.build(app) }
    val settings: DataStoreSettingsRepository by lazy { DataStoreSettingsRepository(app) }
    val playbackState: PlaybackStateStore by lazy { PlaybackStateStore(app) }
    val storage: Storage by lazy { Storage(app) }

    val newPipe: NewPipeBackend by lazy { NewPipeBackend() }
    val piped: PipedBackend by lazy { PipedBackend(app, settings) }
    val invidious: InvidiousBackend by lazy { InvidiousBackend(app) }
    val ytDlp: YtDlpBackend by lazy { YtDlpBackend(app) }
    val navidromeStore: NavidromeStore by lazy { NavidromeStore(app) { db.tracks().legacyServerSongIds() } }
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
class Storage(context: Context) {
    val audioDir: File = File(context.filesDir, "audio")
    val thumbDir: File = File(context.filesDir, "thumbs")

    fun audioFile(id: String, ext: String) = File(audioDir, "$id.$ext")
    fun chaptersFile(id: String) = File(File(audioDir.parentFile, "chapters"), "$id.json")
    fun partFile(id: String) = File(audioDir, "$id.part")
    fun partMetaFile(id: String) = File(audioDir, "$id.part.json")
    fun thumbFile(id: String) = File(thumbDir, "$id.jpg")
    fun squareThumbFile(id: String) = File(thumbDir, "${id}_sq.jpg")

    /** Deletes the audio (any extension), partial download and thumbnails of [id]. Call off the main thread. */
    fun deleteAll(id: String) {
        audioDir.listFiles { f -> f.name.startsWith("$id.") }?.forEach { it.delete() }
        deletePartial(id)
        chaptersFile(id).delete()
        thumbFile(id).delete()
        squareThumbFile(id).delete()
    }

    /** Audio + partial files only; thumbnails stay so the library still looks right. */
    fun deleteAudio(id: String) {
        audioDir.listFiles { f -> f.name.startsWith("$id.") }?.forEach { it.delete() }
        deletePartial(id)
        chaptersFile(id).delete()
    }

    fun deletePartial(id: String) {
        partFile(id).delete()
        partMetaFile(id).delete()
        audioDir.listFiles { f -> f.name.startsWith("$id.ytdlp") }?.forEach { it.delete() }
    }
}
