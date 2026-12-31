package dev.ytlisten.extract

import dev.ytlisten.core.AudioQuality
import dev.ytlisten.core.VideoItem
import dev.ytlisten.core.XId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URI

/** Chooses what to listen to from an HLS master playlist. */
internal object HlsMaster {
    /** [withVideo] means the playlist's segments carry the picture too, because there is no audio on its own. */
    data class Choice(val url: String, val bitrate: Int, val withVideo: Boolean)

    private val ATTRIBUTE = Regex("""([A-Z0-9-]+)=("[^"]*"|[^,]*)""")

    /**
     * The audio playlist that suits [quality], or without one, the smallest video that has sound: the sound is the same in
     * all of them. Null when nothing in the playlist [text] found at [url] has any.
     */
    fun pick(url: String, text: String, quality: AudioQuality): Choice? {
        val base = URI(url)
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.firstOrNull()?.startsWith("#EXTM3U") != true) throw IOException("Not an HLS playlist")
        // Already a list of segments.
        if (lines.any { it.startsWith("#EXTINF:") }) return Choice(url, 0, withVideo = true)

        val audio = lines.filter { it.startsWith("#EXT-X-MEDIA:") }.map(::attributes).filter { it["TYPE"] == "AUDIO" }.mapNotNull { a ->
            // X names its groups after their bitrate: "audio-128000".
            val bitrate = a["GROUP-ID"]?.substringAfterLast('-')?.toIntOrNull() ?: 0
            a["URI"]?.let { AudioCandidate(base.resolve(it).toString(), "audio/mp4", "m4a", bitrate, -1, false) }
        }
        AudioPicker.pick(audio, quality)?.let { return Choice(it.url, it.bitrate, withVideo = false) }

        return lines.zipWithNext().filter { (tag, uri) -> tag.startsWith("#EXT-X-STREAM-INF:") && !uri.startsWith("#") }
            .map { (tag, uri) -> attributes(tag) to uri }
            .filter { (a, _) -> a["CODECS"]?.contains("mp4a") ?: true }
            .minByOrNull { (a, _) -> a["BANDWIDTH"]?.toLongOrNull() ?: Long.MAX_VALUE }
            ?.let { (_, uri) -> Choice(base.resolve(uri).toString(), 0, withVideo = true) }
    }

    private fun attributes(line: String): Map<String, String> =
        ATTRIBUTE.findAll(line.substringAfter(':')).associate { it.groupValues[1] to it.groupValues[2].trim('"') }
}

/** Streams videos and livestreams from X ([XId]), audio only wherever X offers that. */
class XBackend(private val x: XClient = XClient(), client: OkHttpClient? = null) : StreamBackend {
    private val client by lazy { client ?: Http.client }
    override val name = "X"

    override suspend fun resolve(videoId: String, quality: AudioQuality): ResolvedStream {
        XId.broadcastPart(videoId)?.let { id ->
            val broadcast = x.broadcast(id)
            return hls(x.broadcastStream(broadcast), x.broadcastItem(broadcast), quality)
        }
        val (post, index) = requireNotNull(XId.videoParts(videoId)) { "Not a video on X: $videoId" }
        val video = x.post(post).getOrNull(index - 1) ?: throw XException("That post has no video.")
        // A post that shows a livestream is saved under the livestream's own id, except when shared among other links.
        XId.broadcastPart(video.item.id)?.let { return resolve(video.item.id, quality) }
        if (video.hls != null) return hls(video.hls, video.item, quality)
        // Without HLS there are only whole videos. The smallest sounds the same.
        val (bitrate, url) = video.files.minByOrNull { it.first } ?: throw XException("X doesn't offer that video.")
        return stream(url, bitrate.toInt(), video.item, isHls = false)
    }

    private suspend fun hls(master: String, item: VideoItem, quality: AudioQuality): ResolvedStream {
        val request = Request.Builder().url(master).header("User-Agent", Http.BROWSER_UA).build()
        val (url, text) = client.newCall(request).await().use { r ->
            if (!r.isSuccessful) throw HttpStatusException(r.code, master)
            r.request.url.toString() to withContext(Dispatchers.IO) { r.body?.string() }.orEmpty()
        }
        val choice = HlsMaster.pick(url, text, quality) ?: throw XException("That video has no sound.")
        return stream(choice.url, choice.bitrate, item, isHls = true)
    }

    private fun stream(url: String, bitrate: Int, item: VideoItem, isHls: Boolean) = ResolvedStream(
        url = url,
        mimeType = "audio/mp4",
        ext = "m4a",
        bitrate = bitrate,
        contentLength = -1,
        headers = mapOf("User-Agent" to Http.BROWSER_UA),
        source = name,
        backend = name,
        title = item.title,
        channelName = item.channelName,
        channelId = item.channelId,
        durationSec = item.durationSec,
        thumbnailUrl = item.thumbnailUrl,
        isLive = item.isLive,
        isHls = isHls,
    )
}
