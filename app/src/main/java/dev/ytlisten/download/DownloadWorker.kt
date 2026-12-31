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
import androidx.room.withTransaction
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import dev.ytlisten.ListenActivity
import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.SoundCloudId
import dev.ytlisten.core.XId
import dev.ytlisten.core.NavidromeId
import dev.ytlisten.core.hasLocalAudioFile
import dev.ytlisten.data.Engine
import dev.ytlisten.data.TrackEntity
import dev.ytlisten.extract.AllSourcesFailedException
import dev.ytlisten.extract.Chain
import dev.ytlisten.extract.ErrorText
import dev.ytlisten.extract.ResolvedStream
import dev.ytlisten.extract.StillLiveException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/**
 * Downloads one track's audio: resolve through the extractor chain → ranged download → atomic rename → thumbnail.
 * If a stream URL is rejected (403 etc.) it re-resolves with the next backend; yt-dlp direct download is the last resort.
 */
class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private val engine = Engine.get(context)
    private val dao get() = engine.db.tracks()
    private val videoId: String? = params.inputData.getString(KEY_VIDEO_ID)
    private val notificationId = nextNotificationId.getAndIncrement()

    override suspend fun doWork(): Result {
        val id = videoId ?: return Result.failure()
        return workers.withTrack(id) { download(id) }
    }

    private suspend fun download(id: String): Result {
        val track = dao.get(id) ?: return Result.success() // removed meanwhile
        if (track.downloadState == DownloadState.PAUSED.name) return Result.success() // cancelled by user
        if (track.downloadState == DownloadState.DONE.name && withContext(Dispatchers.IO) { track.toTrack().hasLocalAudioFile() }) {
            return Result.success()
        }
        val active = listOf(DownloadState.QUEUED.name, DownloadState.RESOLVING.name, DownloadState.DOWNLOADING.name, DownloadState.FAILED.name, DownloadState.DONE.name)
        dao.transition(id, active, DownloadState.QUEUED.name, null)

        return try {
            limiter.withPermit {
                if (dao.get(id)?.downloadState != DownloadState.QUEUED.name) return@withPermit Result.success()
                foreground(track.title, 0f, indeterminate = true)
                run(track)
                Result.success()
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                // Stopped by the system (constraints, quota) → it will be rescheduled; leave it QUEUED.
                // Cancelled by the user → state is already PAUSED and this conditional update is a no-op.
                dao.transition(id, listOf(DownloadState.RESOLVING.name, DownloadState.DOWNLOADING.name), DownloadState.QUEUED.name, null)
            }
            throw e
        } catch (e: Throwable) {
            val transient = e is AllSourcesFailedException && e.isNetworkOnly || (e is IOException && e !is AllSourcesFailedException && ErrorText.isNetwork(e))
            val msg = (e as? AllSourcesFailedException)?.message ?: ErrorText.short(e)
            Log.w(TAG, "Download $id failed (attempt $runAttemptCount): $msg", e)
            if (transient && runAttemptCount < MAX_ATTEMPTS) {
                dao.transition(id, listOf(DownloadState.QUEUED.name, DownloadState.RESOLVING.name, DownloadState.DOWNLOADING.name), DownloadState.QUEUED.name, "Waiting to retry: $msg")
                Result.retry()
            } else {
                dao.transition(id, listOf(DownloadState.QUEUED.name, DownloadState.RESOLVING.name, DownloadState.DOWNLOADING.name), DownloadState.FAILED.name, msg)
                Result.failure()
            }
        }
    }

    private suspend fun run(track: TrackEntity) {
        val id = track.id
        val storage = engine.storage
        val settings = engine.settings.settings.first()
        val excluded = HashSet<String>()
        val failures = ArrayList<Pair<String, Throwable>>()
        var progressTitle = track.title

        val session = if (NavidromeId.isSong(id)) ServerDownloadSession(engine.navidromeStore.sessions) else null
        val legacyOrigin = if (session != null) {
            val account = engine.navidromeStore.forSong(id)
            session.checkCurrent()
            checkNotNull(account) { "Connect to the original server account and retry." }
            account.requireSong(id)
            account.origin.takeIf { NavidromeId.origin(id) == null }
        } else null
        // Only the resolver has the current sign-in's artwork URL for a server song.
        var thumbJob = if (session == null) engine.scope.launchThumb(id, track.thumbnailUrl) else null

        for (round in 0 until MAX_RESOLVE_ROUNDS) {
            if (dao.transition(id, listOf(DownloadState.QUEUED.name, DownloadState.DOWNLOADING.name, DownloadState.RESOLVING.name), DownloadState.RESOLVING.name, null) == 0) return
            val stream: ResolvedStream = try {
                val resolve = suspend { engine.resolver.resolve(id, exclude = excluded, useCache = excluded.isEmpty()) }
                if (session != null) session.whileCurrent(block = resolve) else resolve()
            } catch (e: AllSourcesFailedException) {
                failures += e.failures
                return finishWithFallback(track, settings.enableYtDlpFallback, failures)
            }
            if (stream.isLive) throw StillLiveException()
            session?.checkCurrent()
            if (session != null && thumbJob == null) thumbJob = engine.scope.launchThumb(id, stream.thumbnailUrl, session)
            dao.backfill(id, stream.title, stream.channelName, stream.channelId, stream.durationSec)
            stream.title?.let { progressTitle = it }
            try {
                downloadStream(id, progressTitle, stream, legacyOrigin, session)
                thumbJob?.join()
                return
            } catch (e: StreamRejectedException) {
                Log.w(TAG, "$id: ${stream.source} URL rejected (${e.code}); trying next backend")
                failures += stream.backend to e
                excluded += stream.backend
                engine.resolver.invalidate(id)
                storage.deletePartial(id)
            }
        }
        finishWithFallback(track, settings.enableYtDlpFallback, failures)
    }

    /** Last resort: direct yt-dlp download; otherwise throws a combined error. */
    private suspend fun finishWithFallback(track: TrackEntity, ytDlpEnabled: Boolean, failures: List<Pair<String, Throwable>>) {
        val id = track.id
        // If yt-dlp only failed at *resolving*, a direct download won't do better.
        val ytDlpResolveFailed = failures.any { it.first == engine.ytDlp.name && it.second !is StreamRejectedException }
        if (!ytDlpEnabled || SoundCloudId.isTrack(id) || XId.isTrack(id) || NavidromeId.isSong(id) || ytDlpResolveFailed || failures.all { ErrorText.isNetwork(it.second) }) {
            throw Chain.failed("download", failures.distinctBy { it.first })
        }
        try {
            if (dao.transition(id, listOf(DownloadState.RESOLVING.name, DownloadState.DOWNLOADING.name), DownloadState.DOWNLOADING.name, null) == 0) return
            val quality = engine.settings.settings.first().audioQuality
            var lastWrite = 0L
            val file = coroutineScope {
                engine.ytDlp.download(id, quality, engine.storage.audioDir) { p ->
                    val now = System.currentTimeMillis()
                    if (now - lastWrite > PROGRESS_INTERVAL_MS) {
                        lastWrite = now
                        launchIO { dao.setProgress(id, p) }
                    }
                }
            }
            val ext = file.extension.ifEmpty { "m4a" }
            val mime = if (ext == "webm") "audio/webm" else "audio/mp4"
            if (!finishDownload(id, file, ext, engine.ytDlp.name, mime)) return
            Thumbnails.cache(engine.storage, id, track.thumbnailUrl)?.let { dao.setLocalThumb(id, it.absolutePath) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            throw Chain.failed("download", (failures + (engine.ytDlp.name to e)).distinctBy { it.first })
        }
    }

    private suspend fun downloadStream(
        id: String,
        title: String,
        stream: ResolvedStream,
        legacyOrigin: String?,
        session: ServerDownloadSession?,
    ) {
        val storage = engine.storage
        val part = storage.partFile(id)
        val meta = storage.partMetaFile(id)
        if (dao.transition(id, listOf(DownloadState.RESOLVING.name), DownloadState.DOWNLOADING.name, null) == 0) return
        var lastDb = 0L
        var lastNotif = 0L
        val onProgress: suspend (Float) -> Unit = { p ->
            session?.checkCurrent()
            val now = System.currentTimeMillis()
            if (now - lastDb >= PROGRESS_INTERVAL_MS) {
                lastDb = now
                dao.setProgress(id, p)
            }
            if (now - lastNotif >= 1_000) {
                lastNotif = now
                foreground(title, p, indeterminate = false)
            }
        }
        val size = if (stream.isHls) HlsDownloader().download(stream, part, meta, onProgress)
        else ChunkedDownloader().download(stream, part, meta, legacyOrigin, session, onProgress)
        if (size <= 0) throw IOException("Downloaded file is empty")
        if (!finishDownload(id, part, stream.ext, stream.source, stream.mimeType, session)) return
        if (stream.chapters.isNotEmpty()) engine.chapters.save(id, stream.chapters)
    }

    /** Serialize the final rename with pause, removal and clear. Both downloaders write in the destination directory. */
    private suspend fun finishDownload(
        id: String,
        file: File,
        ext: String,
        source: String,
        mime: String,
        session: ServerDownloadSession? = null,
    ): Boolean {
        val storage = engine.storage
        val dest = storage.audioFile(id, ext)
        return withContext(Dispatchers.IO + NonCancellable) {
            val commit = suspend {
                engine.db.withTransaction {
                    val size = file.length()
                    if (dao.markDone(id, dest.absolutePath, size, source, mime) == 0) return@withTransaction false
                    // A failed move rolls back the state change. No observer sees DONE before the file exists.
                    if (size == 0L || !file.renameTo(dest)) throw IOException("Couldn't move finished download into place")
                    true
                }
            }
            val saved = if (session == null) commit() else session.commitIfCurrent(commit)
            if (saved) {
                storage.removeAudioFiles(id, keep = dest)
            } else {
                file.delete()
            }
            saved
        }
    }

    private fun kotlinx.coroutines.CoroutineScope.launchThumb(
        id: String,
        url: String?,
        session: ServerDownloadSession? = null,
    ) = launchIO {
        Thumbnails.cache(engine.storage, id, url, session)?.let {
            session?.checkCurrent()
            dao.setLocalThumb(id, it.absolutePath)
        }
    }

    private fun kotlinx.coroutines.CoroutineScope.launchIO(block: suspend () -> Unit) =
        launch(Dispatchers.IO) {
            try { block() } catch (e: CancellationException) { throw e } catch (e: Throwable) { Log.d(TAG, "bg task failed: ${e.message}") }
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
        private const val MAX_ATTEMPTS = 5
        private const val MAX_RESOLVE_ROUNDS = 4
        /** Each write re-runs every query on the tracks table, up to [MAX_PARALLEL] times over; the UI animates between them. */
        private const val PROGRESS_INTERVAL_MS = 1_000L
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
