package dev.ytlisten.ui.common

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.view.textclassifier.TextClassifier
import androidx.core.content.FileProvider
import dev.ytlisten.core.Track
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Remembers links this app put on the clipboard so we never offer them back to the user. */
object ClipboardMemory {
    private val own = mutableSetOf<String>()
    private val dismissed = mutableSetOf<String>()
    private var lastStamp = -1L
    private var lastLink: String? = null

    fun dismiss(link: String) {
        dismissed += link
    }

    fun copy(context: Context, label: String, link: String): Boolean {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
        return try {
            clipboard.setPrimaryClip(ClipData.newPlainText(label, link))
            own += link
            true
        } catch (_: SecurityException) {
            false
        }
    }

    /**
     * A YouTube, Spotify, SoundCloud or Pandora link currently on the clipboard. The content is only read once per clip, and on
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
