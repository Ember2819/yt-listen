package dev.ytlisten.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import dev.ytlisten.YtListenApp
import dev.ytlisten.core.SearchFilter
import dev.ytlisten.core.SearchItem
import dev.ytlisten.core.VideoItem
import dev.ytlisten.data.Engine
import dev.ytlisten.extract.YouTubeLinks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * DEBUG-ONLY engine probe driven over adb. Results are logged under tag "EngineProbe".
 *
 *   adb shell am broadcast -n dev.ytlisten/.debug.EngineProbeReceiver -a dev.ytlisten.debug.PROBE --es cmd <cmd> [--es arg <arg>]
 *
 * cmds: search <q> | add <videoId> | list | play [startIndex] | playid <videoId> | pause | playpause | next | prev
 *       | seek <ms> | sleep <minutes> | state | cancel <id> | retry <id> | remove <id> | files
 *       | ytdlp <id> (force yt-dlp resolve) | ytdlpdl <id> (force yt-dlp direct download) | settings | stuck <id> (orphan DOWNLOADING row)
 *       | ytdlpfallback <true|false>
 *       | updrepo <owner/repo> | updpre <true|false> | updcheck | updinstall (download + verify + install) | updstate | updfile <name in cache/probe>
 */
class EngineProbeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as YtListenApp
        val c = app.container
        val engine = Engine.get(app)
        val cmd = intent.getStringExtra("cmd") ?: "state"
        val arg = intent.getStringExtra("arg")
        val pending = goAsync()
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        fun finishOnce() { if (done.compareAndSet(false, true)) pending.finish() }
        // Background broadcasts ANR after 60s; long commands keep running on the engine scope.
        engine.scope.launch { kotlinx.coroutines.delay(50_000); finishOnce() }
        engine.scope.launch {
            try {
                when (cmd) {
                    "search" -> {
                        val t0 = System.currentTimeMillis()
                        val page = c.search.search(arg ?: "lofi", SearchFilter.VIDEOS)
                        log("search '$arg' -> ${page.items.size} items in ${System.currentTimeMillis() - t0}ms, next=${page.nextPage != null}")
                        page.items.take(10).forEach { item ->
                            when (item) {
                                is SearchItem.Video -> item.video.let { v -> log("  VIDEO ${v.id} dur=${v.durationSec}s live=${v.isLive} '${v.title}' by ${v.channelName}") }
                                is SearchItem.Channel -> log("  CHANNEL ${item.channel.id} ${item.channel.name}")
                            }
                        }
                    }
                    "add" -> {
                        val id = requireNotNull(arg)
                        val v = runCatching { (c.search.resolveLink(id) as? SearchItem.Video)?.video }
                            .onFailure { log("resolveLink failed: ${it.message}") }.getOrNull()
                            ?: VideoItem(id, id, "", null, -1, YouTubeLinks.videoThumbnail(id))
                        c.library.addVideo(v)
                        log("added ${v.id} '${v.title}' dur=${v.durationSec}")
                    }
                    "list" -> listTracks(c)
                    "files" -> withContext(Dispatchers.IO) {
                        listOf(engine.storage.audioDir, engine.storage.thumbDir).forEach { d ->
                            log("dir ${d.absolutePath}:")
                            d.listFiles()?.forEach { f -> log("  ${f.name} ${f.length()}") }
                        }
                    }
                    "play" -> {
                        val tracks = c.library.tracks().first()
                        c.player.playQueue(tracks, arg?.toIntOrNull() ?: 0)
                        log("playQueue ${tracks.size} tracks from ${arg ?: 0}")
                    }
                    "playid" -> {
                        val tracks = c.library.tracks().first()
                        val idx = tracks.indexOfFirst { it.id == arg }
                        c.player.playQueue(tracks, idx.coerceAtLeast(0))
                        log("playQueue ${tracks.size} tracks from index $idx ($arg)")
                    }
                    "pause" -> withContext(Dispatchers.Main) { if (c.player.state.value.isPlaying) c.player.playPause(); log("pause") }
                    "playpause" -> withContext(Dispatchers.Main) { c.player.playPause(); log("playPause") }
                    "next" -> withContext(Dispatchers.Main) { c.player.next(); log("next") }
                    "prev" -> withContext(Dispatchers.Main) { c.player.previous(); log("previous") }
                    "seek" -> withContext(Dispatchers.Main) { c.player.seekTo(arg!!.toLong()); log("seek $arg") }
                    "sleep" -> withContext(Dispatchers.Main) { c.player.setSleepTimer(arg!!.toInt()); log("sleep $arg") }
                    "state" -> {
                        val s = c.player.state.value
                        log("STATE playing=${s.isPlaying} buffering=${s.isBuffering} idx=${s.currentIndex}/${s.queue.size} pos=${s.positionMs} dur=${s.durationMs} buf=${s.bufferedMs} cur=${s.current?.id} '${s.current?.title}' shuffle=${s.shuffle} repeat=${s.repeat} speed=${s.speed} sleepAt=${s.sleepTimerEndsAt} sleepEOT=${s.sleepAtEndOfTrack}")
                        log("QUEUE ${s.queue.joinToString { it.id }}")
                    }
                    "cancel" -> { c.library.cancelDownload(arg!!); log("cancel $arg") }
                    "retry" -> { c.library.retryDownload(arg!!); log("retry $arg") }
                    "remove" -> { c.library.removeTrack(arg!!); log("remove $arg") }
                    "stuck" -> {
                        // Simulate an orphaned row: DOWNLOADING in the DB but no WorkManager job.
                        engine.downloads.cancel(arg!!)
                        kotlinx.coroutines.delay(1_000)
                        engine.db.tracks().setState(arg, dev.ytlisten.core.DownloadState.DOWNLOADING.name, 0.5f, null)
                        log("stuck $arg active=${engine.downloads.isActive(arg)} state=${engine.db.tracks().get(arg)?.downloadState}")
                    }
                    "settings" -> log("settings ${c.settings.settings.first()}")
                    "ytdlpfallback" -> { c.settings.update { it.copy(enableYtDlpFallback = arg.toBoolean()) }; log("ytdlpfallback=$arg") }
                    "ytdlp" -> {
                        val t0 = System.currentTimeMillis()
                        val s = engine.ytDlp.resolve(arg!!, c.settings.settings.first().audioQuality)
                        log("ytdlp resolve ok in ${System.currentTimeMillis() - t0}ms ext=${s.ext} mime=${s.mimeType} br=${s.bitrate} len=${s.contentLength} title='${s.title}' host=${android.net.Uri.parse(s.url).host}")
                        val code = withContext(Dispatchers.IO) {
                            val req = okhttp3.Request.Builder().url(s.url).header("Range", "bytes=0-1023").apply { s.headers.forEach { (k, v) -> header(k, v) } }.build()
                            dev.ytlisten.extract.Http.downloadClient.newCall(req).execute().use { "${it.code} ${it.header("Content-Range")}" }
                        }
                        log("ytdlp url range probe -> $code")
                    }
                    "ytdlpdl" -> {
                        val dir = File(app.cacheDir, "ytdlp-test").apply { mkdirs() }
                        val t0 = System.currentTimeMillis()
                        var lastP = -1
                        val f = engine.ytDlp.download(arg!!, c.settings.settings.first().audioQuality, dir) { p ->
                            val pct = (p * 100).toInt(); if (pct / 10 != lastP / 10) { lastP = pct; log("ytdlp dl $pct%") }
                        }
                        log("ytdlp download ok in ${System.currentTimeMillis() - t0}ms -> ${f.name} ${f.length()} bytes")
                        f.delete()
                    }
                    "updrepo" -> { c.settings.update { it.copy(updateRepo = arg?.let(c.updates::parseRepo)) }; log("updrepo=${c.settings.settings.first().updateRepo}") }
                    "updpre" -> { c.settings.update { it.copy(includePrereleases = arg.toBoolean()) }; log("updpre=$arg") }
                    "updcheck" -> {
                        c.updates.dismiss()
                        c.updates.check(userInitiated = true)
                        log("updcheck current=${c.updates.currentVersion} abis=${android.os.Build.SUPPORTED_ABIS.joinToString()} -> ${c.updates.state.value}")
                    }
                    "updinstall" -> {
                        val st = c.updates.state.value
                        if (st !is dev.ytlisten.core.UpdateState.Available) log("updinstall: no update available ($st)")
                        else {
                            c.updates.downloadAndInstall(st.update)
                            log("updinstall -> ${c.updates.state.value}")
                        }
                    }
                    "updfile" -> {
                        // arg: file name inside cacheDir/probe (copy it there as root). Verifies + installs it.
                        val f = File(File(app.cacheDir, "probe"), requireNotNull(arg))
                        val u = dev.ytlisten.core.AppUpdate(arg, "local $arg", "", 0, f.toURI().toString(), f.length(), "")
                        engine.updates.installLocalApk(f, u)
                        log("updfile $arg (${f.length()} bytes) -> ${c.updates.state.value}")
                    }
                    "updstate" -> log("updstate ${c.updates.state.value}")
                    else -> log("unknown cmd $cmd")
                }
            } catch (t: Throwable) {
                Log.e(TAG, "cmd $cmd failed", t)
            } finally {
                finishOnce()
            }
        }
    }

    private suspend fun listTracks(c: dev.ytlisten.core.AppContainer) {
        val tracks = c.library.tracks().first()
        log("LIBRARY ${tracks.size} tracks")
        tracks.forEach { t ->
            log("  ${t.id} ${t.downloadState} p=${"%.2f".format(t.progress)} src=${t.sourceUsed} size=${t.fileSizeBytes} path=${t.localPath} err=${t.errorMessage} dur=${t.durationSec} pos=${t.lastPositionMs} plays=${t.playCount} '${t.title}'")
        }
    }

    private fun log(msg: String) = Log.i(TAG, msg)

    companion object { private const val TAG = "EngineProbe" }
}
