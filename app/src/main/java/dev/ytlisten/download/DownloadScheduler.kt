package dev.ytlisten.download

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import dev.ytlisten.core.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Enqueues / cancels per-track download work. One unique work per video id. */
class DownloadScheduler(private val context: Context, private val settings: SettingsRepository) {
    private val wm get() = WorkManager.getInstance(context)

    private suspend fun constraints(): Constraints {
        val wifiOnly = runCatching { settings.settings.first().downloadOnWifiOnly }.getOrDefault(false)
        return Constraints.Builder()
            .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresStorageNotLow(true)
            .build()
    }

    private suspend fun request(videoId: String, id: java.util.UUID? = null): OneTimeWorkRequest =
        OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(workDataOf(DownloadWorker.KEY_VIDEO_ID to videoId))
            .setConstraints(constraints())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 20, TimeUnit.SECONDS)
            .addTag(TAG_DOWNLOAD)
            .addTag("$TAG_DOWNLOAD:$videoId")
            .apply { if (id != null) setId(id) }
            .build()

    /** KEEP: an existing pending/running job for this id is left alone (finished ones are replaced). */
    suspend fun enqueue(videoId: String, replace: Boolean = false) {
        val policy = if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
        // A failed database transaction must reach the caller so it can release its QUEUED claim.
        wm.enqueueUniqueWork(uniqueName(videoId), policy, request(videoId)).result.await()
    }

    suspend fun cancel(videoId: String) {
        wm.cancelUniqueWork(uniqueName(videoId)).result.await()
    }

    /** True if there is a pending or running job for [videoId]. */
    suspend fun isActive(videoId: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            wm.getWorkInfosForUniqueWork(uniqueName(videoId)).await().any { !it.state.isFinished }
        }.getOrDefault(false)
    }

    /** Applies a changed Wi-Fi-only setting to jobs that haven't started yet. */
    suspend fun refreshConstraints(videoIds: List<String>) {
        for (vid in videoIds) {
            val infos = runCatching { wm.getWorkInfosForUniqueWork(uniqueName(vid)).await() }.getOrNull() ?: continue
            infos.filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }.forEach { info ->
                runCatching { wm.updateWork(request(vid, info.id)).await() }
            }
        }
    }

    fun schedulePeriodicChannelRefresh() {
        val req = PeriodicWorkRequestBuilder<ChannelRefreshWorker>(6, TimeUnit.HOURS, 1, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresBatteryNotLow(true).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
            .build()
        wm.enqueueUniquePeriodicWork(ChannelRefreshWorker.UNIQUE_NAME, ExistingPeriodicWorkPolicy.KEEP, req)
    }

    companion object {
        const val TAG_DOWNLOAD = "download"
        fun uniqueName(videoId: String) = "download-$videoId"

        const val CHANNEL_DOWNLOADS = "downloads"

        fun createNotificationChannels(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_DOWNLOADS, "Downloads", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Progress of audio downloads"
                    setShowBadge(false)
                },
            )
        }
    }
}

suspend fun supportsUnmeteredDownloads(): Boolean = true
