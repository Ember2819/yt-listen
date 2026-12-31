package dev.ytlisten.ui.common

import dev.ytlisten.core.SoundCloudId
import dev.ytlisten.core.Track
import dev.ytlisten.core.XId
import dev.ytlisten.core.isShareable
import dev.ytlisten.extract.MusicLinks
import dev.ytlisten.extract.XLinks
import dev.ytlisten.extract.YouTubeLinks
import dev.ytlisten.platform.PlatformContext

private val youtubeUrl = Regex(
    """(?:https?://)?(?:(?:www|m|music)\.)?(?:youtube\.com|youtu\.be|youtube-nocookie\.com)/[^\s<>"']+""",
    RegexOption.IGNORE_CASE,
)

/** The first YouTube link inside arbitrary text, if any. */
fun findYouTubeLink(text: String?): String? =
    text?.let { youtubeUrl.find(it)?.value?.trimEnd('.', ',', ')', ']') }

/**
 * The first link inside arbitrary text that Listen can open: YouTube, a Spotify, SoundCloud or Pandora link
 * (see [MusicLinks]), or a post, livestream or account on X (see [XLinks]).
 */
fun findSupportedLink(text: String?): String? = findYouTubeLink(text) ?: MusicLinks.find(text) ?: XLinks.find(text)

/**
 * Shares a playlist as its name followed by `watch_videos` links, which YouTube opens as playlists, and the links of
 * its SoundCloud tracks and videos on X, in the playlist's order. Listen offers to save the whole thing back as a playlist (see [YouTubeLinks.collection]).
 */
fun sharePlaylist(context: PlatformContext, name: String, all: List<Track>) {
    // Songs on a private server have no public link, so they're left out.
    val tracks = all.filter { isShareable(it.id) }
    if (tracks.isEmpty()) return
    val length = tracks.sumOf { it.durationSec.coerceAtLeast(0) }
    val text = buildString {
        appendLine(name)
        appendLine(plural(tracks.size, "track") + if (length > 0) " · ${formatTotal(length)}" else "")
        YouTubeLinks.playlistUrls(tracks.map { it.id }).forEach { appendLine(it) }
    }.trimEnd()
    shareLink(context, name, text)
}

/** Shares one track as its link, or several as a list of titles and links. */
fun shareTracks(context: PlatformContext, all: List<Track>) {
    val tracks = all.filter { isShareable(it.id) }
    when (tracks.size) {
        0 -> return
        1 -> shareLink(context, tracks[0].title, tracks[0].url)
        else -> shareLink(
            context,
            plural(tracks.size, "track"),
            tracks.joinToString("\n\n") { "${it.title}\n${SoundCloudId.url(it.id) ?: XId.url(it.id) ?: YouTubeLinks.shortVideoUrl(it.id)}" },
        )
    }
}
