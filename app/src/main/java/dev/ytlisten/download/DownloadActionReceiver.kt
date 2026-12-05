package dev.ytlisten.download

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dev.ytlisten.data.Engine
import kotlinx.coroutines.launch

/** Handles the "Cancel" action on the download notification. */
class DownloadActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_CANCEL) return
        val id = intent.getStringExtra(EXTRA_VIDEO_ID) ?: return
        val pending = goAsync()
        val engine = Engine.get(context)
        engine.scope.launch {
            try {
                engine.library.cancelDownload(id)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_CANCEL = "dev.ytlisten.action.CANCEL_DOWNLOAD"
        const val EXTRA_VIDEO_ID = "video_id"
    }
}

/** Periodic (~6h) check of auto-download channels for new uploads. */
class ChannelRefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        Engine.get(applicationContext).library.refreshChannels()
        Result.success()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Throwable) {
        if (runAttemptCount < 3) Result.retry() else Result.failure()
    }

    companion object {
        const val UNIQUE_NAME = "channel-refresh"
    }
}
