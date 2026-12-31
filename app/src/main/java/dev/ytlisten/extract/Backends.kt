package dev.ytlisten.extract

import dev.ytlisten.core.AudioQuality
import dev.ytlisten.core.ChannelDetails
import dev.ytlisten.core.Chapter
import dev.ytlisten.core.Page
import dev.ytlisten.core.SearchFilter
import dev.ytlisten.core.SearchItem
import dev.ytlisten.core.VideoItem

/**
 * Extraction backends. Each capability is a separate interface so a backend can implement only what it supports
 * (e.g. yt-dlp only resolves streams). The [ExtractorChain] tries backends in order with timeouts.
 */
interface Backend {
    /** Stable short name, shown to users ("NewPipe", "Piped", "Invidious", "yt-dlp"). */
    val name: String
}

interface SearchBackend : Backend {
    /** [page] is a token this same backend produced earlier (or null for the first page). */
    suspend fun search(query: String, filter: SearchFilter, page: Any?): Page<SearchItem>
    suspend fun suggestions(query: String): List<String>
}

interface ChannelBackend : Backend {
    /** [ref] is a [ChannelRef]. */
    suspend fun channel(ref: ChannelRef): ChannelDetails
    suspend fun channelVideos(channelId: String, page: Any?): Page<VideoItem>
    /** The channel's Live tab: what is on now, then past streams. Scheduled ones are left out, as there is nothing to play yet. */
    suspend fun channelLivestreams(channelId: String, page: Any?): Page<VideoItem>
}

interface StreamBackend : Backend {
    suspend fun resolve(videoId: String, quality: AudioQuality): ResolvedStream
}

/** A playable/downloadable audio stream plus whatever metadata the backend learned about the video. */
data class ResolvedStream(
    val url: String,
    /** e.g. "audio/mp4", "audio/webm" */
    val mimeType: String,
    /** File extension without dot: "m4a", "webm", "opus", "mp3"… */
    val ext: String,
    val bitrate: Int,
    /** Bytes, or -1 if unknown. */
    val contentLength: Long,
    /** Headers that must accompany requests for [url] (e.g. matching User-Agent for the client that minted it). */
    val headers: Map<String, String>,
    /** Backend name, possibly with the instance host: "Piped · pipedapi.kavin.rocks". */
    val source: String,
    /** Backend id without instance, for exclusion on 403. */
    val backend: String,
    val title: String? = null,
    val channelName: String? = null,
    val channelId: String? = null,
    val durationSec: Long = -1,
    val thumbnailUrl: String? = null,
    val isLive: Boolean = false,
    val resolvedAt: Long = System.currentTimeMillis(),
    /** [url] is an HLS playlist of the audio's segments rather than one file. */
    val isHls: Boolean = false,
    /** How long [url] works for, when the backend knows better than [expiresAt]'s guess. */
    val lifetimeMs: Long? = null,
    val chapters: List<Chapter> = emptyList(),
    /** The recording may still be missing its beginning: YouTube takes a while to process a stream that has just ended. */
    val mayBePartial: Boolean = false,
) {
    /** googlevideo URLs carry an `expire` time in epoch seconds, as a parameter or in the path; otherwise assume ~5h. */
    val expiresAt: Long
        get() {
            if (lifetimeMs != null) return resolvedAt + lifetimeMs
            val exp = Regex("[?&/]expire[=/](\\d+)").find(url)?.groupValues?.get(1)?.toLongOrNull()
            return if (exp != null) exp * 1000 - 5 * 60_000 else resolvedAt + 5 * 3600_000L
        }
}

/** How long to go by a live stream's address. It works for hours, but the stream can end at any moment and become a recording. */
internal const val LIVE_LIFETIME_MS = 10 * 60_000L

/** The stream is still on, so there is no whole recording to save yet. */
class StillLiveException : java.io.IOException("Still live. You can save it once the stream has ended.")

/** Opaque page token wrapping a backend-specific cursor, so a page is always continued by the backend that made it. */
data class PageToken(val backend: String, val cursor: Any)

sealed interface ChannelRef {
    data class Id(val id: String) : ChannelRef            // UC…
    data class Handle(val handle: String) : ChannelRef    // without "@"
    data class Custom(val name: String) : ChannelRef      // /c/name
    data class User(val name: String) : ChannelRef        // /user/name

    val url: String
        get() = when (this) {
            is Id -> "https://www.youtube.com/channel/$id"
            is Handle -> "https://www.youtube.com/@$handle"
            is Custom -> "https://www.youtube.com/c/$name"
            is User -> "https://www.youtube.com/user/$name"
        }
}

/** Thrown when every backend failed. [message] is user-readable. */
class AllSourcesFailedException(
    message: String,
    val failures: List<Pair<String, Throwable>>,
) : java.io.IOException(message) {
    /** True when every failure looks like a connectivity problem (worth retrying later). */
    val isNetworkOnly: Boolean
        get() = failures.isNotEmpty() && failures.all { ErrorText.isNetwork(it.second) }
}

/** Shared selection of the best audio stream given the quality preference. */
data class AudioCandidate(
    val url: String,
    val mimeType: String,
    val ext: String,
    val bitrate: Int,
    val contentLength: Long,
    val isOpus: Boolean,
    val isHls: Boolean = false,
)

object AudioPicker {
    fun pick(candidates: List<AudioCandidate>, quality: AudioQuality): AudioCandidate? {
        if (candidates.isEmpty()) return null
        return when (quality) {
            AudioQuality.BEST -> candidates.maxWithOrNull(compareBy<AudioCandidate> { it.bitrate }.thenBy { if (it.isOpus) 1 else 0 })
            AudioQuality.BALANCED -> candidates.minWithOrNull(
                compareBy<AudioCandidate> { kotlin.math.abs(it.bitrate - 128_000) }.thenBy { if (it.isOpus) 1 else 0 },
            )
            AudioQuality.DATA_SAVER -> candidates.minWithOrNull(compareBy<AudioCandidate> { it.bitrate }.thenBy { if (it.isOpus) 0 else 1 })
        }
    }

    fun extForMime(mime: String, fallback: String = "m4a"): String {
        val m = mime.lowercase()
        return when {
            "webm" in m -> "webm"
            "opus" in m || "ogg" in m -> "opus"
            "mp4" in m || "m4a" in m || "aac" in m -> "m4a"
            "mpeg" in m || "mp3" in m -> "mp3"
            else -> fallback
        }
    }

    /** `clen` query param on googlevideo URLs = exact content length. */
    fun clenFromUrl(url: String): Long =
        Regex("[?&]clen=(\\d+)").find(url)?.groupValues?.get(1)?.toLongOrNull() ?: -1L
}

/** Turns exceptions into short strings users can read ("HTTP 403", "timeout", "no connection"…). */
object ErrorText {
    fun isNetwork(t: Throwable): Boolean {
        var c: Throwable? = t
        while (c != null) {
            if (c is java.net.UnknownHostException || c is java.net.ConnectException ||
                c is java.net.NoRouteToHostException || c is java.net.SocketTimeoutException ||
                c is kotlinx.coroutines.TimeoutCancellationException
            ) return true
            c = c.cause
        }
        return false
    }

    fun short(t: Throwable): String {
        val root = generateSequence(t) { it.cause }.take(6).toList()
        root.firstOrNull { it is HttpStatusException }?.let { return "HTTP ${(it as HttpStatusException).code}" }
        if (root.any { it is kotlinx.coroutines.TimeoutCancellationException || it is java.net.SocketTimeoutException || it is java.io.InterruptedIOException && it.message?.contains("timeout", true) == true }) return "timeout"
        if (root.any { it is java.net.UnknownHostException }) return "no connection"
        if (root.any { it is java.net.ConnectException || it is java.net.NoRouteToHostException }) return "unreachable"
        if (root.any { it is javax.net.ssl.SSLException }) return "TLS error"
        root.firstOrNull { it.javaClass.name.endsWith("ReCaptchaException") }?.let { return "rate-limited (captcha)" }
        root.firstOrNull { it.javaClass.simpleName.contains("NotAvailable") || it.javaClass.simpleName.contains("Unavailable") || it.javaClass.simpleName.contains("Private") || it.javaClass.simpleName.contains("AgeRestricted") || it.javaClass.simpleName.contains("Paid") || it.javaClass.simpleName.contains("GeographicRestriction") }
            ?.let { return "unavailable: ${it.message?.take(80) ?: it.javaClass.simpleName}" }
        val msg = t.message?.lineSequence()?.firstOrNull()?.trim()?.take(90)
        return if (msg.isNullOrBlank()) t.javaClass.simpleName else msg
    }
}
