package dev.ytlisten.extract

import dev.ytlisten.core.Chapters
import dev.ytlisten.core.AudioQuality
import dev.ytlisten.core.SoundCloudId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod

/**
 * Streams SoundCloud tracks ([SoundCloudId]) from SoundCloud, through NewPipeExtractor. Only what SoundCloud plays
 * to anyone for free: Go+ tracks, region-blocked tracks and DRM-protected streams are refused here, never worked around.
 */
class SoundCloudBackend : StreamBackend {
    override val name = "SoundCloud"

    override suspend fun resolve(videoId: String, quality: AudioQuality): ResolvedStream {
        val page = requireNotNull(SoundCloudId.url(videoId)) { "Not a SoundCloud track: $videoId" }
        NewPipeInit.ensure()
        return runInterruptible(Dispatchers.IO) {
            val track = ServiceList.SoundCloud.getStreamExtractor(page).apply { fetchPage() }
            val best = pick(track.audioStreams, quality)
                ?: throw IllegalStateException("SoundCloud doesn't offer this track's audio")
            ResolvedStream(
                url = best.url,
                mimeType = best.mimeType,
                ext = best.ext,
                bitrate = best.bitrate,
                contentLength = best.contentLength,
                headers = mapOf("User-Agent" to Http.BROWSER_UA),
                source = name,
                backend = name,
                title = track.name,
                channelName = track.uploaderName,
                durationSec = track.length,
                // DJ sets often have their tracklist in the description.
                chapters = Chapters.of(emptyList(), runCatching { track.description?.content }.getOrNull(), track.length),
                thumbnailUrl = runCatching { NewPipeBackend.bestImage(track.thumbnails) }.getOrNull(), // some have no artwork
                isHls = best.extra == DeliveryMethod.HLS,
                lifetimeMs = URL_LIFETIME_MS,
            )
        }
    }

    companion object {
        /** SoundCloud's signed URLs are short-lived, and don't say for how long in a way worth relying on. */
        private const val URL_LIFETIME_MS = 10 * 60_000L

        /** The stream to use: MP3 or AAC, as one file or HLS; one file when both come at the same bitrate. */
        internal fun pick(streams: List<AudioStream>, quality: AudioQuality): AudioCandidate? {
            val candidates = streams.mapNotNull { s ->
                val hls = s.deliveryMethod == DeliveryMethod.HLS
                if (!s.isUrl || (!hls && s.deliveryMethod != DeliveryMethod.PROGRESSIVE_HTTP)) return@mapNotNull null
                val (mime, ext) = when (s.format) {
                    MediaFormat.MP3 -> "audio/mpeg" to "mp3"
                    MediaFormat.M4A -> "audio/mp4" to "m4a"
                    else -> return@mapNotNull null // Ogg Opus over HLS is something ExoPlayer can't play
                }
                AudioCandidate(s.content, mime, ext, s.averageBitrate.coerceAtLeast(0) * 1000, -1, false, s.deliveryMethod)
            }
            return AudioPicker.pick(candidates.sortedBy { it.extra == DeliveryMethod.HLS }, quality)
        }
    }
}
