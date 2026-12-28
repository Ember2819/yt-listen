package dev.ytlisten.data

import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import dev.ytlisten.download.DownloadScheduler
import dev.ytlisten.extract.closeExtractorPreferences
import dev.ytlisten.platform.AppLog
import dev.ytlisten.playback.DesktopPlayer
import dev.ytlisten.ui.common.UiDeps
import dev.ytlisten.update.DesktopUpdateManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.NetworkInterface

/** One instance per locked profile, with no dependency on a running window or external service. */
class Engine(directory: File) : SharedEngine(directory) {
    private val database = lazy { openDatabase(app) }
    override val db by database
    override val storage by lazy { Storage(app) }
    override val settings by lazy { DataStoreSettingsRepository(preferences("settings")) }
    val playbackState by lazy { PlaybackStateStore(preferences("playback_state")) }
    val updates by lazy { DesktopUpdateManager(settings, scope) }
    val library by lazy { RoomLibraryRepository(this) }
    private val uiLibrary by lazy { DesktopUiLibrary(library, scope) }
    private val scheduler = lazy { DownloadScheduler(this) }
    val downloads by scheduler
    private val controller = lazy { DesktopPlayer(this) }
    val player by controller

    private fun preferences(name: String) = PreferenceDataStoreFactory.create(
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        scope = CoroutineScope(scope.coroutineContext + Dispatchers.IO),
        produceFile = { File(app, "datastore/$name.preferences_pb") },
    )

    /** Open Room, read settings and restore the paused player during window creation. */
    internal fun start() {
        background("Couldn’t read settings") { settings.settings.first() }
        background("Couldn’t restore playback") { player }
        background("Couldn’t reconcile downloads") { library.reconcileCompletedDownloads() }
        background("Couldn’t recover downloads") {
            downloads.schedulePeriodicChannelRefresh()
            library.recoverPendingDownloads()
        }
    }

    private fun background(failure: String, run: suspend () -> Unit) = scope.launch(Dispatchers.IO) {
        try {
            run()
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            AppLog.w("Startup", failure, e)
        }
    }

    internal fun uiDeps() = UiDeps(
        settings = settings, search = search, library = uiLibrary, player = player,
        updates = updates, navidrome = navidrome, lyrics = lyrics, chapters = chapters,
        hasNetwork = ::hasNetwork,
    )

    /** Stop producers before shutting down DataStore and the database they write to. */
    suspend fun shutdown() = withContext(NonCancellable + Dispatchers.IO) {
        try {
            if (controller.isInitialized()) player.shutdown()
            if (scheduler.isInitialized()) downloads.shutdown()
        } finally {
            scope.coroutineContext.job.cancelAndJoin()
            closeExtractorPreferences(app)
            if (database.isInitialized()) db.close()
        }
    }
}

private fun hasNetwork(): Boolean = runCatching {
    NetworkInterface.getNetworkInterfaces()?.asSequence()?.any { network ->
        network.isUp && !network.isLoopback && network.inetAddresses.asSequence().any {
            !it.isLoopbackAddress && !it.isLinkLocalAddress
        }
    } == true
}.getOrDefault(true)
