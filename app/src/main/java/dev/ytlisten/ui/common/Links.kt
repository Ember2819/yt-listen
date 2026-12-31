package dev.ytlisten.ui.common

import dev.ytlisten.core.isShareable
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.view.textclassifier.TextClassifier
import androidx.core.content.FileProvider
import dev.ytlisten.core.SoundCloudId
import dev.ytlisten.core.Track
import dev.ytlisten.core.XId
import dev.ytlisten.extract.MusicLinks
import dev.ytlisten.extract.XLinks
import dev.ytlisten.extract.YouTubeLinks
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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

/** Remembers links this app put on the clipboard so we never offer them back to the user. */
object ClipboardMemory {
    private val own = mutableSetOf<String>()
    private val dismissed = mutableSetOf<String>()
    private var lastStamp = -1L
    private var lastLink: String? = null

    fun dismiss(link: String) {
        dismissed += link
    }

    fun copy(context: Context, label: String, link: String) {
        own += link
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText(label, link))
    }

    /**
     * A YouTube, Spotify, SoundCloud, Pandora or X link currently on the clipboard. The content is only read once per clip, and on
     * Android 12+ only when the system already classified it as containing a URL, so we do not
     * trigger the "pasted from clipboard" notice for unrelated text.
     */
    fun peek(context: Context): String? {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return null
        return try {
            val description = clipboard.primaryClipDescription ?: return null
            if (!description.hasMimeType("text/*")) return null
            if (description.timestamp != lastStamp) {
                if (!mightBeUrl(description)) {
                    lastStamp = description.timestamp
                    lastLink = null
                } else {
                    val text = clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                    lastStamp = description.timestamp
                    lastLink = findSupportedLink(text)
                }
            }
            lastLink?.takeUnless { it in own || it in dismissed }
        } catch (_: Exception) {
            null
        }
    }

    private fun mightBeUrl(description: ClipDescription): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        if (description.classificationStatus != ClipDescription.CLASSIFICATION_COMPLETE) return true
        return description.getConfidenceScore(TextClassifier.TYPE_URL) > 0.4f
    }
}

fun shareLink(context: Context, title: String, url: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, title)
        putExtra(Intent.EXTRA_TEXT, url)
    }
    context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/**
 * Shares a playlist as its name followed by `watch_videos` links, which YouTube opens as playlists, and the links of
 * its SoundCloud tracks and videos on X, in the playlist's order. Listen offers to save the whole thing back as a playlist (see [YouTubeLinks.collection]).
 */
fun sharePlaylist(context: Context, name: String, all: List<Track>) {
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
fun shareTracks(context: Context, all: List<Track>) {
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

/**
 * Sends a downloaded track's audio to another app. FileProvider presents the track title to the receiver.
 * Returns false when there is no audio on the device.
 */
suspend fun shareAudioFile(context: Context, track: Track): Boolean {
    val source = track.localPath?.let(::File) ?: return false
    val ext = source.extension.ifEmpty { "m4a" }
    val shared = withContext(Dispatchers.IO) {
        copyForSharing(source, File(context.cacheDir, SHARED_DIR), track.fileSizeBytes)
    } ?: return false
    val safe = track.title.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), " ").replace(Regex("\\s+"), " ").trim().take(80)
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", shared, "${safe.ifEmpty { track.id }}.$ext")
    val send = Intent(Intent.ACTION_SEND).apply {
        type = audioMimeType(ext)
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_TITLE, track.title)
        clipData = ClipData.newRawUri(track.title, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    return true
}

private const val SHARED_DIR = "shared"

/** A receiver may still be opening the previous URI when the listener shares another track. */
internal fun copyForSharing(source: File, dir: File, recordedBytes: Long = 0): File? {
    if (!source.isFile) return null
    val expected = source.length()
    if (expected <= 0 || (recordedBytes > 0 && expected != recordedBytes)) return null
    dir.mkdirs()
    val staleBefore = System.currentTimeMillis() - 60 * 60_000L
    dir.listFiles()?.filter { it.lastModified() < staleBefore }?.forEach { it.delete() }
    val copy = File.createTempFile("track-", ".${source.extension.ifEmpty { "m4a" }}", dir)
    try {
        val copied = source.inputStream().use { input -> copy.outputStream().use { output -> input.copyTo(output) } }
        if (copied != expected) {
            copy.delete()
            return null
        }
        return copy
    } catch (e: Exception) {
        copy.delete()
        throw e
    }
}

private fun audioMimeType(ext: String) = when (ext.lowercase()) {
    "m4a", "mp4", "aac" -> "audio/mp4"
    "webm", "weba" -> "audio/webm"
    "opus", "ogg" -> "audio/ogg"
    "mp3" -> "audio/mpeg"
    else -> "audio/*"
}
