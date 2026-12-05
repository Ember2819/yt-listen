package dev.ytlisten.ui.common

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.view.textclassifier.TextClassifier

private val youtubeUrl = Regex(
    """(?:https?://)?(?:(?:www|m|music)\.)?(?:youtube\.com|youtu\.be|youtube-nocookie\.com)/[^\s<>"']+""",
    RegexOption.IGNORE_CASE,
)

/** The first YouTube link inside arbitrary text, if any. */
fun findYouTubeLink(text: String?): String? =
    text?.let { youtubeUrl.find(it)?.value?.trimEnd('.', ',', ')', ']') }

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
     * A YouTube link currently on the clipboard. The content is only read once per clip, and on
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
                    lastLink = findYouTubeLink(text)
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
