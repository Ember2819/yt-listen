package dev.ytlisten.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.window.isTraySupported
import dev.ytlisten.ui.LocalDesktopControls
import dev.ytlisten.ui.Shortcut
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.dp
import dev.ytlisten.core.AppUpdate
import dev.ytlisten.platform.windows
import dev.ytlisten.ui.components.PillButton
import dev.ytlisten.ui.components.PillStyle
import java.awt.Dialog
import java.awt.EventQueue
import java.awt.FileDialog
import java.awt.Frame
import java.awt.KeyboardFocusManager
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.util.UUID

// The desktop half of Settings. AndroidSettings.kt declares the same names for the phone.

internal const val DEVICE = "computer"
internal const val REDUCED_MOTION_DETAIL = "Paused while reduced motion is on."
internal const val AUTO_CHECK_DETAIL = "Looks for a new release once a day and shows it here."
internal const val REPO_TRUST_HINT = "Updates open its release page, so choose one you trust."
internal const val UNMETERED_ONLY_TITLE = "Unmetered networks only"
/** Whether the toggle shows before the first support check finishes. */
internal const val UNMETERED_ALWAYS_SUPPORTED = false
internal const val UPDATE_ACTION = "Open release page"
/** The update button already opens the release page. */
internal const val SHOW_RELEASE_LINK = false

internal fun ImageBitmap.toPreview(): ImageBitmap = this

@Suppress("UNUSED_PARAMETER")
internal fun canVibrateWithBass(context: File): Boolean = false

@Suppress("UNUSED_PARAMETER")
internal fun fontLicense(context: File): String =
    checkNotNull(BackupDocument::class.java.getResourceAsStream("/raw/font_license_ofl.txt")) { "Font license is missing" }
        .bufferedReader().use { it.readText() }

/** The window icon isn't configurable, and desktop systems don't ask apps for notification permission. */
@Composable
internal fun LauncherIconSetting() = Unit

@Composable
internal fun PlatformSettingsRows() {
    val controls = LocalDesktopControls.current
    Column {
        SettingsGroup("Desktop", first = false) {
            ValueRow("Keyboard shortcuts", "Playback, navigation and device sync.", {
                controls.commands.trySend(Shortcut.Help)
            }, trailing = "F1")
            ValueRow(
                "Background playback",
                if (isTraySupported || controls.statusNotifier) "Close the window during playback or a download to keep Listen in the system tray."
                else "Minimize this window to keep playing and downloading.",
                null,
            )
        }
    }
}

/** Desktop updates never reach the install step. If one did, the release page is still the way forward. */
@Composable
internal fun InstallPermission(update: AppUpdate, onInstall: (AppUpdate) -> Unit, onDismiss: () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        PillButton(UPDATE_ACTION, { onInstall(update) }, compact = true)
        PillButton("Later", onDismiss, style = PillStyle.Ghost, compact = true)
    }
}

/**
 * Writes beside the target and swaps the file in on close, so a failed export leaves an existing
 * backup of the same name untouched.
 */
internal data class FileBackupDocument(private val file: File) : BackupDocument {
    override fun displayName(): String = file.name
    override fun openInput(): InputStream = file.inputStream()
    override fun openOutput(): OutputStream = ReplacingOutputStream(file.toPath())
    /** The stream removes its own partial file. The target is either complete or was never touched. */
    override fun discard() = Unit
}

private class ReplacingOutputStream private constructor(
    private val target: Path,
    private val part: Path,
    private val channel: FileChannel,
) : FilterOutputStream(Channels.newOutputStream(channel)) {
    private var failed = false
    private var closed = false

    override fun write(b: Int) = guard { out.write(b) }
    override fun write(b: ByteArray, off: Int, len: Int) = guard { out.write(b, off, len) }

    private inline fun guard(write: () -> Unit) {
        try {
            write()
        } catch (e: IOException) {
            failed = true
            throw e
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            channel.use { if (!failed) it.force(true) }
            if (failed) return
            try {
                Files.move(part, target, ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(part, target, REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(part)
        }
    }

    companion object {
        operator fun invoke(chosen: Path): ReplacingOutputStream {
            // Follow a link to the real file instead of replacing the link.
            val target = if (Files.exists(chosen)) chosen.toRealPath() else chosen.toAbsolutePath()
            val part = target.resolveSibling(".listen-${UUID.randomUUID()}.part")
            return ReplacingOutputStream(target, part, FileChannel.open(part, CREATE_NEW, WRITE))
        }
    }
}

/** Adds the extension if it was left off, unless that would silently overwrite a file the dialog never asked about. */
internal fun backupTarget(chosen: File): File {
    if (chosen.extension.isNotEmpty()) return chosen
    val named = File(chosen.path + "." + LibraryTransfer.EXTENSION)
    return if (named.exists()) chosen else named
}

private val imageExtensions = listOf("jpg", "jpeg", "png", "webp", "gif", "bmp")

@Composable
internal fun rememberWallpaperPicker(onPicked: (File) -> Unit, onFailure: () -> Unit): () -> Unit {
    val picked by rememberUpdatedState(onPicked)
    val failed by rememberUpdatedState(onFailure)
    return remember {
        {
            chooseFile("Choose a wallpaper", FileDialog.LOAD, {
                // Windows ignores filename filters but accepts patterns as the initial name.
                if (windows) file = imageExtensions.joinToString(";") { "*.$it" }
                else setFilenameFilter { _, name -> name.substringAfterLast('.', "").lowercase() in imageExtensions }
            }) { result -> result.onSuccess { if (it != null) picked(it) }.onFailure { failed() } }
        }
    }
}

/** Asks where to save, given a suggested file name. [onPicked] gets null when the listener backs out. */
@Composable
internal fun rememberExportPicker(onPicked: (BackupDocument?) -> Unit, onFailure: () -> Unit): (String) -> Unit {
    val picked by rememberUpdatedState(onPicked)
    val failed by rememberUpdatedState(onFailure)
    return remember {
        { name ->
            chooseFile("Export library", FileDialog.SAVE, { file = name }) { result ->
                result.onSuccess { picked(it?.let { chosen -> FileBackupDocument(backupTarget(chosen)) }) }.onFailure { failed() }
            }
        }
    }
}

/** Every file is offered: a backup may have been renamed, and its contents are checked before anything is added. */
@Composable
internal fun rememberImportPicker(onPicked: (BackupDocument?) -> Unit, onFailure: () -> Unit): () -> Unit {
    val picked by rememberUpdatedState(onPicked)
    val failed by rememberUpdatedState(onFailure)
    return remember {
        {
            chooseFile("Import library", FileDialog.LOAD, {}) { result ->
                result.onSuccess { picked(it?.let(::FileBackupDocument)) }.onFailure { failed() }
            }
        }
    }
}



/**
 * Shows the system's file dialog. It blocks in a nested event loop, so it runs as its own event instead of
 * inside a Compose click or frame. [onResult] is called on the UI thread, with null when cancelled.
 */
internal fun chooseFile(title: String, mode: Int, configure: FileDialog.() -> Unit, onResult: (Result<File?>) -> Unit) {
    EventQueue.invokeLater {
        val result = try {
            val dialog = when (val owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow) {
                is Dialog -> FileDialog(owner, title, mode)
                else -> FileDialog(owner as? Frame, title, mode)
            }
            try {
                // The Linux startup archive uses lib/app as the working directory.
                // Start file pickers somewhere writable and independent of app upgrades.
                dialog.directory = System.getProperty("user.home")
                dialog.configure()
                dialog.isVisible = true
                Result.success(dialog.files.firstOrNull())
            } finally {
                dialog.dispose()
            }
        } catch (e: Exception) {
            Result.failure(e)
        } catch (e: LinkageError) {
            // A JVM without a usable windowing toolkit.
            Result.failure(e)
        }
        onResult(result)
    }
}
