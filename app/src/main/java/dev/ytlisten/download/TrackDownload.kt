package dev.ytlisten.download

import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.NavidromeId
import dev.ytlisten.core.SoundCloudId
import dev.ytlisten.core.XId
import dev.ytlisten.core.hasLocalAudioFile
import dev.ytlisten.data.Engine
import dev.ytlisten.data.TrackEntity
import dev.ytlisten.data.withTransaction
import dev.ytlisten.extract.AllSourcesFailedException
import dev.ytlisten.extract.Chain
import dev.ytlisten.extract.ErrorText
import dev.ytlisten.extract.ResolvedStream
import dev.ytlisten.extract.StillLiveException
import dev.ytlisten.platform.AppLog
import dev.ytlisten.platform.elapsedRealtime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

internal enum class DownloadResult { SUCCESS, RETRY, FAILURE }

/** Resolves and saves one track, using the same transfer and database rules on both platforms. */
internal class TrackDownload(private val engine: Engine) {
    private val dao get() = engine.db.tracks()

    suspend fun attempt(
        id: String,
        runAttemptCount: Int,
        foreground: suspend (String, Float, Boolean) -> Unit = { _, _, _ -> },
    ): DownloadResult {
        val track = dao.get(id) ?: return DownloadResult.SUCCESS // removed meanwhile
        if (track.downloadState == DownloadState.PAUSED.name) return DownloadResult.SUCCESS // cancelled by user
        if (track.downloadState == DownloadState.DONE.name && withContext(Dispatchers.IO) { track.toTrack().hasLocalAudioFile() }) {
            return DownloadResult.SUCCESS
        }
        if (dao.transition(id, STARTABLE, DownloadState.QUEUED.name, null) == 0) return DownloadResult.SUCCESS

        return try {
            foreground(track.title, 0f, true)
            run(track, foreground)
            DownloadResult.SUCCESS
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                // A stopped transfer can be recovered from the pending claim.
                // Cancelled by the user → state is already PAUSED and this conditional update is a no-op.
                dao.transition(id, TRANSFERRING, DownloadState.QUEUED.name, null)
            }
            throw e
        } catch (e: Throwable) {
            currentCoroutineContext().ensureActive()
            val transient = e is AllSourcesFailedException && e.isNetworkOnly || (e is IOException && e !is AllSourcesFailedException && ErrorText.isNetwork(e))
            val msg = (e as? AllSourcesFailedException)?.message ?: ErrorText.short(e)
            AppLog.w(TAG, "Download $id failed (attempt $runAttemptCount): $msg", e)
            if (transient && runAttemptCount < MAX_ATTEMPTS) {
                dao.transition(id, PENDING, DownloadState.QUEUED.name, "Waiting to retry: $msg")
                DownloadResult.RETRY
            } else {
                dao.transition(id, PENDING, DownloadState.FAILED.name, msg)
                DownloadResult.FAILURE
            }
        }
    }

    private suspend fun run(track: TrackEntity, foreground: suspend (String, Float, Boolean) -> Unit) = coroutineScope {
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
        if (session == null) launchThumb(id, track.thumbnailUrl)
        var serverThumbnailStarted = false

        for (round in 0 until MAX_RESOLVE_ROUNDS) {
            if (dao.transition(id, PENDING, DownloadState.RESOLVING.name, null) == 0) return@coroutineScope
            val stream: ResolvedStream = try {
                val resolve = suspend { engine.resolver.resolve(id, exclude = excluded, useCache = excluded.isEmpty()) }
                if (session != null) session.whileCurrent(block = resolve) else resolve()
            } catch (e: AllSourcesFailedException) {
                failures += e.failures
                finishWithFallback(id, settings.enableYtDlpFallback, failures)
                return@coroutineScope
            }
            if (stream.isLive) throw StillLiveException()
            session?.checkCurrent()
            if (session != null && !serverThumbnailStarted && stream.thumbnailUrl != null) {
                launchThumb(id, stream.thumbnailUrl, session)
                serverThumbnailStarted = true
            }
            dao.backfill(id, stream.title, stream.channelName, stream.channelId, stream.durationSec)
            stream.title?.let { progressTitle = it }
            try {
                downloadStream(id, progressTitle, stream, legacyOrigin, session, foreground)
                return@coroutineScope
            } catch (e: StreamRejectedException) {
                AppLog.w(TAG, "$id: ${stream.source} URL rejected (${e.code}); trying next backend")
                failures += stream.backend to e
                excluded += stream.backend
                engine.resolver.invalidate(id)
                storage.deletePartial(id)
            }
        }
        finishWithFallback(id, settings.enableYtDlpFallback, failures)
    }

    /** Last resort: direct yt-dlp download; otherwise throws a combined error. */
    private suspend fun finishWithFallback(id: String, ytDlpEnabled: Boolean, failures: List<Pair<String, Throwable>>) {
        // If yt-dlp only failed at *resolving*, a direct download won't do better.
        val ytDlpResolveFailed = failures.any { it.first == engine.ytDlp.name && it.second !is StreamRejectedException }
        if (!ytDlpEnabled || SoundCloudId.isTrack(id) || XId.isTrack(id) || NavidromeId.isSong(id) || ytDlpResolveFailed || failures.all { ErrorText.isNetwork(it.second) }) {
            throw Chain.failed("download", failures.distinctBy { it.first })
        }
        try {
            if (dao.transition(id, TRANSFERRING, DownloadState.DOWNLOADING.name, null) == 0) return
            val quality = engine.settings.settings.first().audioQuality
            var lastWrite = -PROGRESS_INTERVAL_MS
            val file = coroutineScope {
                engine.ytDlp.download(id, quality, engine.storage.audioDir) { p ->
                    val now = elapsedRealtime()
                    if (now - lastWrite >= PROGRESS_INTERVAL_MS) {
                        lastWrite = now
                        launchIO { dao.setProgress(id, p) }
                    }
                }
            }
            val ext = file.extension.ifEmpty { "m4a" }
            val mime = if (ext == "webm") "audio/webm" else "audio/mp4"
            finishDownload(id, file, ext, engine.ytDlp.name, mime)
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
        foreground: suspend (String, Float, Boolean) -> Unit,
    ) {
        val storage = engine.storage
        val part = storage.partFile(id)
        val meta = storage.partMetaFile(id)
        if (dao.transition(id, listOf(DownloadState.RESOLVING.name), DownloadState.DOWNLOADING.name, null) == 0) return
        var lastDb = -PROGRESS_INTERVAL_MS
        var lastNotif = -PROGRESS_INTERVAL_MS
        val onProgress: suspend (Float) -> Unit = { p ->
            session?.checkCurrent()
            val now = elapsedRealtime()
            if (now - lastDb >= PROGRESS_INTERVAL_MS) {
                lastDb = now
                dao.setProgress(id, p)
            }
            if (now - lastNotif >= PROGRESS_INTERVAL_MS) {
                lastNotif = now
                foreground(title, p, false)
            }
        }
        val size = if (stream.isHls) {
            val transfer = suspend { HlsDownloader().download(stream, part, meta, onProgress) }
            if (session == null) transfer() else session.whileCurrent(block = transfer)
        } else {
            ChunkedDownloader().download(stream, part, meta, legacyOrigin, session, onProgress)
        }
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
        currentCoroutineContext().ensureActive()
        val storage = engine.storage
        val dest = storage.audioFile(id, ext)
        return withContext(Dispatchers.IO + NonCancellable) {
            val commit = suspend {
                engine.db.withTransaction {
                    val size = file.length()
                    if (dao.markDone(id, dest.absolutePath, size, source, mime) == 0) return@withTransaction false
                    // A failed move rolls back the state change. No observer sees DONE before the file exists.
                    if (size <= 0L) throw IOException("Downloaded file is empty")
                    Files.move(file.toPath(), dest.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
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

    private fun CoroutineScope.launchThumb(
        id: String,
        url: String?,
        session: ServerDownloadSession? = null,
    ) = launchIO {
        Thumbnails.cache(engine.storage, id, url, session)?.let {
            val save = suspend { dao.setLocalThumb(id, it.absolutePath) }
            if (session == null) save() else session.commitIfCurrent(save)
        }
    }

    private fun CoroutineScope.launchIO(block: suspend () -> Unit) =
        launch(Dispatchers.IO) {
            try { block() } catch (e: CancellationException) { throw e } catch (e: Throwable) { AppLog.d(TAG, "bg task failed: ${e.message}") }
        }

    private companion object {
        const val TAG = "TrackDownload"
        const val MAX_ATTEMPTS = 5
        const val MAX_RESOLVE_ROUNDS = 4
        const val PROGRESS_INTERVAL_MS = 1_000L
        val TRANSFERRING = listOf(DownloadState.RESOLVING.name, DownloadState.DOWNLOADING.name)
        val PENDING = listOf(DownloadState.QUEUED.name) + TRANSFERRING
        val STARTABLE = PENDING + listOf(DownloadState.FAILED.name, DownloadState.DONE.name)
    }
}
