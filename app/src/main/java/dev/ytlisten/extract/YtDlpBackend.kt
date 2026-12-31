package dev.ytlisten.extract

import android.content.Context
import android.util.Log
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import dev.ytlisten.core.Chapter
import dev.ytlisten.core.Chapters
import dev.ytlisten.core.AudioQuality
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Last-resort backend: bundled yt-dlp (Python) via youtubedl-android. Heavy (first init unpacks Python), so it's
 * initialised lazily off the main thread, and updated at most once a day in the background because yt-dlp goes stale.
 */
class YtDlpBackend(private val context: Context) : StreamBackend {
    override val name = "yt-dlp"

    private val initMutex = Mutex()
    @Volatile private var ready = false
    private val prefs = context.getSharedPreferences("ytdlp", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val seq = AtomicInteger()

    /**
     * An update rewrites yt-dlp's zip in place; a Python process reading it at that moment dies with
     * "ZipImportError: bad local file header". [gate] is held by an update for its whole duration (after waiting for
     * running processes to finish) and briefly by each process start, so the two never overlap.
     */
    private val gate = Mutex()
    private val running = AtomicInteger()

    suspend fun ensureInit() {
        if (ready) return
        initMutex.withLock {
            if (ready) return
            withContext(Dispatchers.IO) {
                // No FFmpeg module: audio-only single-format downloads need no muxing or transcoding.
                YoutubeDL.getInstance().init(context.applicationContext)
            }
            ready = true
        }
        maybeUpdate()
    }

    /** Updates yt-dlp at most once per day, in the background. */
    fun maybeUpdate(force: Boolean = false) {
        val last = prefs.getLong(KEY_UPDATED_AT, 0)
        if (!force && System.currentTimeMillis() - last < 24 * 3600_000L) return
        prefs.edit().putLong(KEY_UPDATED_AT, System.currentTimeMillis()).apply()
        scope.launch {
            try {
                ensureInit()
                gate.withLock {
                    while (running.get() > 0) kotlinx.coroutines.delay(250)
                    val status = YoutubeDL.getInstance().updateYoutubeDL(context.applicationContext, YoutubeDL.UpdateChannel.STABLE)
                    Log.i(TAG, "yt-dlp update: $status (${YoutubeDL.getInstance().versionName(context)})")
                }
            } catch (t: Throwable) {
                Log.w(TAG, "yt-dlp update failed", t)
                prefs.edit().putLong(KEY_UPDATED_AT, System.currentTimeMillis() - 20 * 3600_000L).apply() // retry in ~4h
            }
        }
    }

    private fun formatSelector(quality: AudioQuality) = when (quality) {
        AudioQuality.BEST -> "bestaudio[ext=m4a]/bestaudio[ext=webm]/bestaudio"
        AudioQuality.BALANCED -> "bestaudio[abr<=160][ext=m4a]/bestaudio[abr<=160]/bestaudio"
        AudioQuality.DATA_SAVER -> "worstaudio[ext=webm]/worstaudio"
    }

    override suspend fun resolve(videoId: String, quality: AudioQuality): ResolvedStream {
        ensureInit()
        val processId = "resolve-$videoId-${seq.incrementAndGet()}"
        val request = YoutubeDLRequest("https://www.youtube.com/watch?v=$videoId").apply {
            addOption("-f", formatSelector(quality))
            addOption("--dump-json")
            addOption("--no-playlist")
            addOption("--no-warnings")
            addOption("--socket-timeout", 15)
        }
        val out = runKillable(processId) { YoutubeDL.getInstance().execute(request, processId).out }
        val o = Http.json.parseToJsonElement(out.lineSequence().first { it.trimStart().startsWith("{") }).obj()
            ?: throw java.io.IOException("yt-dlp returned no data")
        val live = o.bool("is_live") == true
        val hls = o.str("protocol")?.startsWith("m3u8") == true
        val url = o.str("url") ?: throw java.io.IOException("yt-dlp returned no URL")
        val ext = when (val e = o.str("ext")) { "m4a", "mp4" -> "m4a"; "webm" -> "webm"; null -> "m4a"; else -> e }
        val headers = o.objAt("http_headers")?.let { h ->
            h.entries.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }.toMap()
        } ?: emptyMap()
        return ResolvedStream(
            url = url,
            mimeType = if (ext == "webm") "audio/webm" else "audio/mp4",
            ext = ext,
            bitrate = ((o.long("abr") ?: o.long("tbr") ?: 0) * 1000).toInt(),
            contentLength = o.long("filesize") ?: AudioPicker.clenFromUrl(url),
            headers = headers.filterKeys { it.equals("User-Agent", true) || it.equals("Referer", true) || it.equals("Origin", true) }
                .ifEmpty { mapOf("User-Agent" to Http.BROWSER_UA) },
            source = name,
            backend = name,
            title = o.str("title"),
            channelName = o.str("channel") ?: o.str("uploader"),
            channelId = o.str("channel_id"),
            durationSec = if (live) -1 else o.long("duration") ?: -1,
            isLive = live,
            isHls = hls,
            mayBePartial = hls && !live,
            lifetimeMs = LIVE_LIFETIME_MS.takeIf { live },
            thumbnailUrl = o.str("thumbnail"),
            chapters = Chapters.of(
                o.arrAt("chapters").orEmpty().mapNotNull { it.obj() }.mapNotNull { c ->
                    // Seconds, usually as a decimal ("90.0").
                    c.str("start_time")?.toDoubleOrNull()?.let { Chapter((it * 1000).toLong(), c.str("title").orEmpty()) }
                },
                o.str("description"),
                o.long("duration") ?: -1,
            ),
        )
    }

    /**
     * Downloads the audio directly with yt-dlp into [dir] as `<videoId>.<ext>` (no transcoding). Returns the file.
     * Used when every HTTP strategy failed.
     */
    suspend fun download(videoId: String, quality: AudioQuality, dir: File, onProgress: (Float) -> Unit): File {
        ensureInit()
        dir.mkdirs()
        val processId = "download-$videoId"
        val tmpPrefix = "$videoId.ytdlp"
        dir.listFiles { f -> f.name.startsWith(tmpPrefix) }?.forEach { it.delete() }
        val request = YoutubeDLRequest("https://www.youtube.com/watch?v=$videoId").apply {
            addOption("-f", formatSelector(quality))
            addOption("-o", File(dir, "$tmpPrefix.%(ext)s").absolutePath)
            addOption("--no-playlist")
            addOption("--no-mtime")
            addOption("--no-warnings")
            addOption("--socket-timeout", 20)
            addOption("--retries", 5)
            addOption("--http-chunk-size", "5M")
            // No FFmpeg is bundled: skip post-download container fixups, which otherwise crash probing for it
            // ("'NoneType' object has no attribute 'lower'"). ExoPlayer plays the raw DASH m4a/webm fine.
            addOption("--fixup", "never")
        }
        runKillable(processId) {
            YoutubeDL.getInstance().execute(request, processId) { progress, _, _ -> onProgress((progress / 100f).coerceIn(0f, 1f)) }
        }
        return dir.listFiles { f -> f.name.startsWith(tmpPrefix) && !f.name.endsWith(".part") && !f.name.endsWith(".ytdl") }
            ?.maxByOrNull { it.length() }
            ?: throw java.io.IOException("yt-dlp finished but produced no file")
    }

    private suspend fun <T> runKillable(processId: String, block: () -> T): T {
        gate.withLock { running.incrementAndGet() } // waits while an update is replacing the files
        try {
            return runKillableInternal(processId, block)
        } finally {
            running.decrementAndGet()
        }
    }

    private suspend fun <T> runKillableInternal(processId: String, block: () -> T): T =
        suspendCancellableCoroutine { cont ->
            val job = scope.launch {
                val r = runCatching { runInterruptible { block() } }
                if (cont.isActive) cont.resumeWith(r)
            }
            cont.invokeOnCancellation {
                runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
                job.cancel()
            }
        }

    companion object {
        private const val TAG = "YtDlp"
        private const val KEY_UPDATED_AT = "updated_at"
    }
}
