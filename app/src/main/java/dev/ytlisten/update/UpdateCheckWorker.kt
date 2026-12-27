package dev.ytlisten.update

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.ytlisten.ListenActivity
import dev.ytlisten.core.AppUpdate
import dev.ytlisten.core.UpdateState
import dev.ytlisten.data.Engine
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

/** Daily background check; posts a notification once per new version. */
class UpdateCheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val engine = Engine.get(applicationContext)
        val settings = engine.settings.settings.first()
        if (!settings.autoCheckUpdates || engine.updates.effectiveRepo() == null) return Result.success()
        engine.updates.check(userInitiated = false)
        val available = engine.updates.state.value as? UpdateState.Available ?: return Result.success()
        UpdateNotifications.notifyAvailable(applicationContext, available.update)
        return Result.success()
    }

    companion object {
        const val UNIQUE_NAME = "update-check"

        fun schedule(context: Context, enabled: Boolean) {
            val wm = WorkManager.getInstance(context)
            if (!enabled) {
                wm.cancelUniqueWork(UNIQUE_NAME)
                return
            }
            val req = PeriodicWorkRequestBuilder<UpdateCheckWorker>(1, TimeUnit.DAYS, 4, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.HOURS)
                .setInitialDelay(1, TimeUnit.HOURS)
                .build()
            wm.enqueueUniquePeriodicWork(UNIQUE_NAME, ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}

object UpdateNotifications {
    const val CHANNEL = "updates"
    private const val NOTIFICATION_ID = 0x5550

    /**
     * Intent extra that tells ListenActivity to open the Settings tab. Value: [OPEN_SETTINGS].
     */
    const val EXTRA_OPEN_SCREEN = "dev.ytlisten.extra.OPEN_SCREEN"
    const val OPEN_SETTINGS = "settings"
    const val ACTION_SHOW_UPDATE = "dev.ytlisten.action.SHOW_UPDATE"

    private const val PREFS = "updater"
    private const val KEY_NOTIFIED = "notified_version"

    fun cancelAvailable(context: Context) {
        NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
    }

    fun createChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "A new version of Listen is available"
                setShowBadge(true)
            },
        )
    }

    fun notifyAvailable(context: Context, update: AppUpdate) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_NOTIFIED, null) == update.versionName) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        createChannel(context)
        val open = Intent(context, ListenActivity::class.java)
            .setAction(ACTION_SHOW_UPDATE)
            .putExtra(EXTRA_OPEN_SCREEN, OPEN_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pi = PendingIntent.getActivity(context, NOTIFICATION_ID, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Listen ${update.versionName} available")
            .setContentText("Tap to review and install the update.")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
            prefs.edit().putString(KEY_NOTIFIED, update.versionName).apply()
        } catch (_: SecurityException) {
        }
    }
}
