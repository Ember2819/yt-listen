package dev.ytlisten.extract

import dev.ytlisten.core.AudioQuality
import dev.ytlisten.core.Chapter
import dev.ytlisten.core.Chapters
import kotlinx.serialization.SerializationException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException

internal fun ytDlpVideoUrl(videoId: String): String {
    require(YouTubeLinks.isVideoId(videoId)) { "Invalid YouTube video ID" }
    return "https://www.youtube.com/watch?v=$videoId"
}

internal fun ytDlpFormat(quality: AudioQuality) = when (quality) {
    AudioQuality.BEST -> "bestaudio[ext=m4a]/bestaudio[ext=webm]/bestaudio"
    AudioQuality.BALANCED -> "bestaudio[abr<=160][ext=m4a]/bestaudio[abr<=160]/bestaudio"
    AudioQuality.DATA_SAVER -> "worstaudio[ext=webm]/worstaudio"
}

private val audioExtension = Regex("[a-z0-9]{1,8}")

internal fun ytDlpAudioExtension(value: String): String? = value.lowercase().takeIf(audioExtension::matches)

internal fun parseYtDlpStream(output: String, source: String): ResolvedStream {
    val line = output.lineSequence().firstOrNull { it.trimStart().startsWith("{") }
        ?: throw IOException("yt-dlp returned no data")
    val o = try {
        Http.json.parseToJsonElement(line).obj() ?: throw IOException("yt-dlp returned no data")
    } catch (_: SerializationException) {
        throw IOException("yt-dlp returned invalid metadata")
    }
    val live = o.bool("is_live") == true
    val hls = o.str("protocol")?.startsWith("m3u8") == true
    val url = o.str("url")?.takeIf {
        val parsed = it.toHttpUrlOrNull()
        parsed != null && parsed.username.isEmpty() && parsed.password.isEmpty()
    } ?: throw IOException("yt-dlp returned no usable audio URL")
    val ext = when (val e = o.str("ext")?.let(::ytDlpAudioExtension)) {
        "mp4", null -> "m4a"
        else -> e
    }
    val headers = o.objAt("http_headers")?.let { fields ->
        fields.keys.mapNotNull { key ->
            if (key.lowercase() !in setOf("user-agent", "referer", "origin")) return@mapNotNull null
            fields.str(key)?.takeIf { value -> value.all { it == '\t' || it in ' '..'~' } }?.let { key to it }
        }.toMap()
    }.orEmpty()
    val duration = if (live) -1 else o.long("duration") ?: -1
    return ResolvedStream(
        url = url,
        mimeType = when (ext) {
            "webm" -> "audio/webm"
            "opus", "ogg" -> "audio/ogg"
            "mp3" -> "audio/mpeg"
            "aac" -> "audio/aac"
            "flac" -> "audio/flac"
            else -> "audio/mp4"
        },
        ext = ext,
        bitrate = ((o.long("abr") ?: o.long("tbr") ?: 0).coerceIn(0, Int.MAX_VALUE / 1000L) * 1000).toInt(),
        contentLength = o.long("filesize") ?: AudioPicker.clenFromUrl(url),
        headers = headers.ifEmpty { mapOf("User-Agent" to Http.BROWSER_UA) },
        source = source,
        backend = source,
        title = o.str("title"),
        channelName = o.str("channel") ?: o.str("uploader"),
        channelId = o.str("channel_id"),
        durationSec = duration,
        thumbnailUrl = o.str("thumbnail"),
        isLive = live,
        isHls = hls,
        mayBePartial = hls && !live,
        lifetimeMs = LIVE_LIFETIME_MS.takeIf { live },
        chapters = Chapters.of(
            o.arrAt("chapters").orEmpty().mapNotNull { it.obj() }.mapNotNull { c ->
                c.str("start_time")?.toDoubleOrNull()?.let { Chapter((it * 1000).toLong(), c.str("title").orEmpty()) }
            },
            o.str("description"),
            duration,
        ),
    )
}
