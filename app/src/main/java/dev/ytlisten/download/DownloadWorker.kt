package dev.ytlisten.download

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import dev.ytlisten.ListenActivity
import dev.ytlisten.data.Engine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicInteger

/** WorkManager entry point and foreground notification for a track download. */
class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val videoId: String? = params.inputData.getString(KEY_VIDEO_ID)
    private val notificationId = nextNotificationId.getAndIncrement()

    override suspend fun doWork(): Result {
        val id = videoId ?: return Result.failure()
        val engine = Engine.get(applicationContext)
        return workers.withTrack(id) {
            limiter.withPermit {
                when (TrackDownload(engine).attempt(id, runAttemptCount, ::foreground)) {
                    DownloadResult.SUCCESS -> Result.success()
                    DownloadResult.RETRY -> Result.retry()
                    DownloadResult.FAILURE -> Result.failure()
                }
            }
        }
    }

    // ---- foreground notification ----

    private suspend fun foreground(title: String, progress: Float, indeterminate: Boolean) {
        try {
            setForeground(foregroundInfo(title, progress, indeterminate))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // e.g. ForegroundServiceStartNotAllowedException when started from the background: keep going without it.
            Log.d(TAG, "setForeground failed: ${e.message}")
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo("Preparing download…", 0f, true)

    private fun foregroundInfo(title: String, progress: Float, indeterminate: Boolean): ForegroundInfo {
        val id = videoId ?: ""
        val notification = buildNotification(applicationContext, id, title, progress, indeterminate)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notificationId, notification)
        }
    }

    companion object {
        const val KEY_VIDEO_ID = "video_id"
        private const val TAG = "DownloadWorker"
        private const val MAX_PARALLEL = 3

        // Start above the updater's notification ID (0x5550).
        private val nextNotificationId = AtomicInteger(0x6000)

        /** Process-wide cap on parallel downloads. Waiting workers stay QUEUED. */
        private val limiter = Semaphore(MAX_PARALLEL)
        private val workers = TrackDownloadLock()

        fun buildNotification(context: Context, videoId: String, title: String, progress: Float, indeterminate: Boolean): Notification {
            val open = PendingIntent.getActivity(
                context, 0, Intent(context, ListenActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val cancel = PendingIntent.getBroadcast(
                context, 0,
                Intent(context, DownloadActionReceiver::class.java).setAction(DownloadActionReceiver.ACTION_CANCEL)
                    .setData(Uri.fromParts("ytlisten-download", videoId, null))
                    .putExtra(DownloadActionReceiver.EXTRA_VIDEO_ID, videoId),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            return NotificationCompat.Builder(context, DownloadScheduler.CHANNEL_DOWNLOADS)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(title.ifBlank { "Downloading audio" })
                .setContentText(if (indeterminate) "Finding audio stream…" else "${(progress * 100).toInt()}%")
                .setProgress(100, (progress * 100).toInt(), indeterminate)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setContentIntent(open)
                .addAction(0, "Cancel", cancel)
                .build()
        }
    }
}
