package dev.ytlisten.data

import android.content.Context
import dev.ytlisten.core.PlayerController
import dev.ytlisten.download.DownloadScheduler
import dev.ytlisten.playback.MediaControllerPlayer
import dev.ytlisten.playback.PlaybackSaveSequence
import dev.ytlisten.update.GitHubUpdateManager

/**
 * Process-wide engine graph (manual DI). Shared by the UI's AppContainer, WorkManager workers and the playback
 * service so they all use the same database, caches and instance health.
 */
class Engine private constructor(context: Context) : SharedEngine(context.applicationContext) {
    internal val playbackSaves = PlaybackSaveSequence(scope)

    override val db: AppDatabase by lazy { AppDatabase.build(app) }
    override val settings: DataStoreSettingsRepository by lazy { DataStoreSettingsRepository(app.settingsStore) }
    val playbackState: PlaybackStateStore by lazy { PlaybackStateStore(app.playbackStore) }
    override val storage: Storage by lazy { Storage(app.filesDir) }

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
