package dev.ytlisten.media

import dev.ytlisten.core.PlayerState
import dev.ytlisten.core.RepeatMode
import dev.ytlisten.extract.MusicLinks
import dev.ytlisten.extract.YouTubeLinks
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.types.Variant
import java.net.URI

internal const val MIN_RATE = 0.25
internal const val MAX_RATE = 3.0
internal val mprisUriSchemes = listOf("http", "https", "spotify")
private const val NO_TRACK = "$MPRIS_PATH/TrackList/NoTrack"

internal val PlayerState.occurrence get() = queueOccurrences.getOrNull(currentIndex)
internal val PlayerState.active get() = isPlaying || isBuffering
internal val PlayerState.canGoNext
    get() = current != null && (currentIndex < queue.lastIndex || repeat == RepeatMode.ALL && queue.size > 1)

internal fun trackPath(occurrence: Long?) =
    occurrence?.let { "$MPRIS_PATH/Track/${java.lang.Long.toUnsignedString(it)}" } ?: NO_TRACK

internal fun Long.mprisMicros() = coerceIn(0L, Long.MAX_VALUE / 1_000) * 1_000

internal fun PlayerState.mprisProperties(volume: Float, stopped: Boolean): Map<String, Variant<*>> = mapOf(
    "PlaybackStatus" to Variant(when {
        current == null || stopped -> "Stopped"
        active -> "Playing"
        else -> "Paused"
    }),
    "LoopStatus" to Variant(when (repeat) {
        RepeatMode.OFF -> "None"
        RepeatMode.ONE -> "Track"
        RepeatMode.ALL -> "Playlist"
    }),
    "Rate" to Variant(speed.toDouble()),
    "Shuffle" to Variant(shuffle),
    "Metadata" to Variant(metadata(), "a{sv}"),
    "Volume" to Variant(volume.toDouble()),
    "MinimumRate" to Variant(MIN_RATE),
    "MaximumRate" to Variant(MAX_RATE),
    "CanGoNext" to Variant(canGoNext),
    "CanGoPrevious" to Variant(current != null),
    "CanPlay" to Variant(current != null),
    "CanPause" to Variant(current != null),
    "CanSeek" to Variant(current != null),
    "CanControl" to Variant(true),
)

private fun PlayerState.metadata(): Map<String, Variant<*>> {
    val track = current ?: return emptyMap()
    return buildMap {
        put("mpris:trackid", Variant(DBusPath(trackPath(occurrence))))
        put("xesam:title", Variant(track.title.replace("\u0000", "")))
        put("xesam:artist", Variant(listOfNotNull(track.channelName.replace("\u0000", "").takeIf(String::isNotBlank)), "as"))
        if (durationMs > 0) put("mpris:length", Variant(durationMs.mprisMicros()))
        if (YouTubeLinks.isVideoId(track.id)) {
            // Derive public URLs from the video ID. Track URLs and source artwork can carry credentials.
            put("mpris:artUrl", Variant(YouTubeLinks.videoThumbnail(track.id)))
            put("xesam:url", Variant(YouTubeLinks.shortVideoUrl(track.id)))
        }
    }
}

/** The player's clock and download progress can change without changing any published property. */
internal fun PlayerState.hasSameMprisProperties(other: PlayerState): Boolean =
    current?.id == other.current?.id && current?.title == other.current?.title &&
        current?.channelName == other.current?.channelName && occurrence == other.occurrence &&
        active == other.active && durationMs == other.durationMs && canGoNext == other.canGoNext &&
        shuffle == other.shuffle && repeat == other.repeat && speed == other.speed

internal fun mprisOpenLink(text: String): String? {
    val uri = try {
        URI(text)
    } catch (_: java.net.URISyntaxException) {
        return null
    }
    val scheme = uri.scheme?.lowercase() ?: return null
    if (scheme !in mprisUriSchemes) return null
    if (scheme == "spotify") return text.takeIf { MusicLinks.find(text) == text }

    val host = uri.host?.lowercase() ?: return null
    if (uri.rawUserInfo != null || uri.port != -1) return null
    val youtube = host == "youtube.com" || host.endsWith(".youtube.com") ||
        host in setOf("youtu.be", "www.youtu.be", "youtube-nocookie.com", "www.youtube-nocookie.com")
    if (youtube) {
        return text.takeIf {
            YouTubeLinks.parse(it) != null || YouTubeLinks.playlistId(it) != null || YouTubeLinks.collection(it) != null
        }
    }
    val page = text.substringBefore('#').substringBefore('?')
    return page.takeIf { MusicLinks.find(it) == it }
}
