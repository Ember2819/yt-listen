package dev.ytlisten

import android.app.Application
import android.util.Log
import dev.ytlisten.core.AppContainer
import dev.ytlisten.core.DownloadState
import dev.ytlisten.data.Engine
import dev.ytlisten.download.DownloadScheduler
import dev.ytlisten.extract.NewPipeInit
import dev.ytlisten.update.UpdateCheckWorker
import dev.ytlisten.update.UpdateNotifications
import dev.ytlisten.widget.ListenWidgets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class YtListenApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        val engine = Engine.get(this)

        DownloadScheduler.createNotificationChannels(this)
        UpdateNotifications.createChannel(this)
        // Redraw home screen widgets from their saved state (restores their buttons after a force stop).
        ListenWidgets.onProcessStart(this)

        engine.scope.launch(Dispatchers.IO) {
            // NewPipe init is cheap but keep it off the main thread.
            runCatching { NewPipeInit.ensure() }.onFailure { Log.w(TAG, "NewPipe init failed", it) }
        }

        engine.scope.launch {
            try {
                engine.db.tracks().removeSignedArtwork()
                engine.downloads.schedulePeriodicChannelRefresh()
                // Re-enqueue downloads that were interrupted (process death, reboot) and have no active work.
                // KEEP policy leaves already pending/running jobs untouched.
                engine.db.tracks().pending().forEach { t ->
                    if (!engine.downloads.isActive(t.id)) {
                        engine.db.tracks().transition(
                            t.id,
                            listOf(DownloadState.RESOLVING.name, DownloadState.DOWNLOADING.name),
                            DownloadState.QUEUED.name,
                            null,
                        )
                        engine.downloads.enqueue(t.id)
                    }
                }
            } catch (e: Throwable) {
                Log.w(TAG, "Startup maintenance failed", e)
            }
        }

        // Daily update check while auto-check is on and a repo is configured (in Settings or the build default).
        engine.scope.launch {
            runCatching { engine.updates.cleanUpOldDownloads() }
            engine.settings.settings
                .map { it.autoCheckUpdates && (it.updateRepo?.let(engine.updates::parseRepo) ?: BuildConfig.DEFAULT_UPDATE_REPO.takeIf(String::isNotBlank)) != null }
                .distinctUntilChanged()
                .collect { enabled -> runCatching { UpdateCheckWorker.schedule(this@YtListenApp, enabled) } }
        }

        // Apply a changed Wi-Fi-only setting to downloads that haven't started yet.
        engine.scope.launch {
            engine.settings.settings.map { it.downloadOnWifiOnly }.distinctUntilChanged().drop(1).collect {
                runCatching { engine.downloads.refreshConstraints(engine.db.tracks().pending().map { t -> t.id }) }
            }
        }
    }

    companion object {
        private const val TAG = "YtListenApp"
    }
}
