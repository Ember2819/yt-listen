package dev.ytlisten.ui.common

import dev.ytlisten.core.Track
import dev.ytlisten.core.hasLocalAudioFile
import dev.ytlisten.platform.PlatformContext
import dev.ytlisten.ui.settings.chooseFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Only Search checks for supported links, once on focus. Never read the clipboard in the background. */
object ClipboardMemory {
    private var ignored: String? = null

    fun dismiss(link: String) { ignored = link }

    @Suppress("UNUSED_PARAMETER")
    fun copy(context: PlatformContext, label: String, link: String): Boolean = runCatching {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(link), null)
        ignored = findSupportedLink(link)
        true
    }.getOrDefault(false)

    @Suppress("UNUSED_PARAMETER")
    fun peek(context: PlatformContext): String? = runCatching {
        val clipboard = Toolkit.getDefaultToolkit().systemClipboard
        if (!clipboard.isDataFlavorAvailable(DataFlavor.stringFlavor)) return null
        val text = clipboard.getData(DataFlavor.stringFlavor) as? String ?: return null
        findSupportedLink(text.take(16_384))?.takeUnless { it == ignored }
    }.getOrNull()
}

internal data class SharedLinks(val title: String, val text: String)
internal val sharedLinks = MutableStateFlow<SharedLinks?>(null)

@Suppress("UNUSED_PARAMETER")
fun shareLink(context: PlatformContext, title: String, url: String) {
    sharedLinks.value = SharedLinks(title, url)
}

/** Use a file dialog instead of an Android share intent. Cancellation is not a missing download. */
@Suppress("UNUSED_PARAMETER")
suspend fun shareAudioFile(context: PlatformContext, track: Track): Boolean {
    val source = track.localPath?.let(::File) ?: return false
    if (!withContext(Dispatchers.IO) { track.hasLocalAudioFile() }) return false
    val title = track.title.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), " ").trim().take(80).ifBlank { track.id }
    val target = suspendCancellableCoroutine<File?> { continuation ->
        chooseFile("Save audio as", FileDialog.SAVE, { file = "$title.${source.extension.ifBlank { "m4a" }}" }) { result ->
            continuation.resumeWith(result)
        }
    } ?: return true
    return withContext(Dispatchers.IO) { copyAudio(source, target, track.fileSizeBytes) }
}

internal fun copyAudio(source: File, target: File, expected: Long): Boolean {
    val length = source.length()
    if (!source.isFile || length == 0L || (expected > 0 && expected != length)) return false
    if (target.exists() && Files.isSameFile(source.toPath(), target.toPath())) return true
    val destination = target.toPath().toAbsolutePath()
    val part = Files.createTempFile(destination.parent, ".listen-audio-", ".part")
    try {
        val copied = source.inputStream().use { input -> Files.newOutputStream(part).use { input.copyTo(it) } }
        if (copied != length) throw IOException("The source changed while copying.")
        try {
            Files.move(part, destination, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(part, destination, StandardCopyOption.REPLACE_EXISTING)
        }
        return true
    } finally {
        Files.deleteIfExists(part)
    }
}
