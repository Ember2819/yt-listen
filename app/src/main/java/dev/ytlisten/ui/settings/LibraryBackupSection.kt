package dev.ytlisten.ui.settings

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.ytlisten.core.LibraryImportResult
import dev.ytlisten.core.LibraryRepository
import dev.ytlisten.core.NavidromeServer
import dev.ytlisten.data.LibraryBackupException
import dev.ytlisten.ui.common.plural
import dev.ytlisten.ui.components.PillButton
import dev.ytlisten.ui.components.PillStyle
import dev.ytlisten.ui.dither.DitherProgressBar
import dev.ytlisten.ui.theme.Slate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.OutputStream
import java.time.LocalDate

/** Where a library export or import stands. */
sealed interface BackupState {
    data object Idle : BackupState
    /** A file was picked for import and waits for the listener to confirm. */
    data class ConfirmImport(val uri: Uri, val name: String?) : BackupState
    data object Exporting : BackupState
    data object Importing : BackupState
    data class Exported(val name: String?) : BackupState
    data class Imported(val result: LibraryImportResult) : BackupState
    data class Failed(val message: String) : BackupState
}

private val BackupState.transferring: Boolean
    get() = this == BackupState.Exporting || this == BackupState.Importing

internal val BackupState.canPick: Boolean
    get() = !transferring && this !is BackupState.ConfirmImport

/** Runs in AppViewModel's scope so leaving Settings does not interrupt a file operation. */
internal class LibraryTransfer(
    private val library: LibraryRepository,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<BackupState>(BackupState.Idle)
    val state: StateFlow<BackupState> = _state.asStateFlow()

    private val busy: Boolean get() = _state.value.transferring

    /** The name offered in the system "save as" screen. */
    fun suggestedFileName(): String = "Listen library ${LocalDate.now()}.$EXTENSION"

    fun export(resolver: ContentResolver, uri: Uri) = export(
        displayName = { displayName(resolver, uri) },
        openOutput = { resolver.openOutputStream(uri, "wt") },
        discard = { DocumentsContract.deleteDocument(resolver, uri) },
    )

    internal fun export(
        displayName: suspend () -> String?,
        openOutput: () -> OutputStream?,
        discard: () -> Unit,
    ) {
        if (busy) return
        _state.value = BackupState.Exporting
        scope.launch {
            // CreateDocument has already created the destination before returning its URI.
            var saved = false
            try {
                val name = displayName()
                withContext(Dispatchers.IO) {
                    // Finish and validate the size before opening the output stream.
                    val bytes = ByteArrayOutputStream()
                    library.exportLibrary(bytes)
                    val output = openOutput() ?: throw FileNotFoundException("No output stream")
                    output.use { bytes.writeTo(it) }
                    saved = true
                }
                _state.value = BackupState.Exported(name)
            } catch (e: Exception) {
                if (!saved) withContext(NonCancellable) {
                    withContext(Dispatchers.IO) { runCatching { discard() } }
                }
                if (e is CancellationException) {
                    _state.value = BackupState.Idle
                    throw e
                }
                _state.value = BackupState.Failed((e as? LibraryBackupException)?.message
                    ?: "Couldn’t save the backup. Check the destination and available space.")
            }
        }
    }

    /** A file was picked: ask before anything is added. */
    fun pickedImport(resolver: ContentResolver, uri: Uri) {
        if (busy) return
        val pending = BackupState.ConfirmImport(uri, null)
        _state.value = pending
        scope.launch {
            val name = displayName(resolver, uri)
            _state.compareAndSet(pending, pending.copy(name = name))
        }
    }

    fun confirmImport(resolver: ContentResolver, uri: Uri, legacyServer: NavidromeServer?) {
        val pending = _state.value as? BackupState.ConfirmImport ?: return
        if (pending.uri != uri || !_state.compareAndSet(pending, BackupState.Importing)) return
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val input = resolver.openInputStream(uri) ?: throw FileNotFoundException("No input stream")
                    try {
                        library.importLibrary(input, legacyServer)
                    } finally {
                        // Closing the read stream cannot undo the import transaction.
                        runCatching { input.close() }
                    }
                }
                _state.value = BackupState.Imported(result)
            } catch (e: CancellationException) {
                _state.value = BackupState.Idle
                throw e
            } catch (e: Exception) {
                _state.value = BackupState.Failed((e as? LibraryBackupException)?.message
                    ?: "Couldn’t import this file. Check that it’s readable and your device has enough space.")
            }
        }
    }

    /** The dialog also closes after confirmation. Leave a fast import's result visible. */
    fun closeConfirmation(uri: Uri) {
        _state.update { if (it is BackupState.ConfirmImport && it.uri == uri) BackupState.Idle else it }
    }

    fun dismiss() {
        if (!busy) _state.value = BackupState.Idle
    }

    private suspend fun displayName(resolver: ContentResolver, uri: Uri): String? = withContext(Dispatchers.IO) {
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.take(100) else null
            }
        }.getOrNull()
    }

    companion object {
        const val EXTENSION = "listen"
        /** Any type: the system doesn't know `.listen`, so filtering by MIME would hide the file. */
        val IMPORT_TYPES = arrayOf("*/*")
        /** Avoid providers appending .gz to a .listen name. */
        const val EXPORT_TYPE = "application/octet-stream"
    }
}

/** What an import added, in words. */
internal fun LibraryImportResult.summary(): String {
    val parts = listOfNotNull(
        tracksAdded.takeIf { it > 0 }?.let { plural(it, "track") },
        playlistsAdded.takeIf { it > 0 }?.let { plural(it, "playlist") },
        channelsAdded.takeIf { it > 0 }?.let { plural(it, "channel") },
        favoritesAdded.takeIf { it > 0 }?.let { plural(it, "favourite") },
    )
    return buildList {
        if (parts.size == 1) add("Added ${parts.first()}.")
        if (parts.size >= 2) add("Added ${parts.dropLast(1).joinToString(", ")} and ${parts.last()}.")
        if (tracksUpdated > 0) add("Updated ${plural(tracksUpdated, "existing track")}.")
        if (playlistsUpdated > 0) add("Added songs to ${plural(playlistsUpdated, "existing playlist")}.")
        if (skippedTracks > 0) add("Skipped ${plural(skippedTracks, "unsupported track")}.")
        if (serverTracksAdded > 0) add("Stream server tracks with the original Navidrome account.")
        if (isEmpty()) add("Everything in this backup is already in your library.")
    }.joinToString(" ")
}

internal const val IMPORT_CONSEQUENCES =
    "Merge tracks, favourites, playlists and channels. Existing downloads and titles stay in place. " +
        "New tracks stream until you download them. Play history and channel auto-download preferences are included.\n\n" +
        "Older server songs without an account stay unlinked by default. Use Link server account from a song’s menu to link it later."

/** The rows inside the "Library backup" settings group. */
@Composable
internal fun LibraryBackupContent(
    state: BackupState,
    pickerOpen: Boolean,
    onExport: () -> Unit,
    onImport: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = Slate.colors
    Column(
        Modifier
            .fillMaxWidth()
            .animateContentSize()
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        when (state) {
            BackupState.Exporting, BackupState.Importing -> {
                val exporting = state == BackupState.Exporting
                BackupStatus(if (exporting) "Exporting library…" else "Importing library…", null)
                Text(
                    if (exporting) "Writing your tracks, favourites, channels and playlists." else "Merging tracks, favourites, channels and playlists.",
                    Modifier.padding(top = 2.dp),
                    style = Slate.type.small,
                    color = colors.textSecondary,
                )
                Spacer(Modifier.height(12.dp))
                DitherProgressBar({ 0f }, Modifier.fillMaxWidth(), indeterminate = true)
            }
            else -> {
                Text("Export or import your library", style = Slate.type.bodyStrong)
                Text(
                    "Save tracks, favourites, playlists, channels and per-track play history in a small .${LibraryTransfer.EXTENSION} file. " +
                        "Audio, playlist pins, sign-in details and daily listening stats stay on this device.",
                    style = Slate.type.small,
                    color = colors.textSecondary,
                )
                when (state) {
                    is BackupState.Exported -> Result(
                        "Library exported",
                        state.name?.let { "Saved as $it." } ?: "Saved.",
                        colors.positive,
                        onDismiss,
                    )
                    is BackupState.Imported -> Result("Import finished", state.result.summary(), colors.positive, onDismiss)
                    is BackupState.Failed -> Result("Something went wrong", state.message, colors.danger, onDismiss)
                    else -> Unit
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val canPick = !pickerOpen && state.canPick
                    PillButton("Export", onExport, style = PillStyle.Secondary, enabled = canPick, compact = true)
                    PillButton("Import", onImport, style = PillStyle.Secondary, enabled = canPick, compact = true)
                }
            }
        }
    }
}

@Composable
private fun Result(title: String, detail: String, dot: Color, onDismiss: () -> Unit) {
    Spacer(Modifier.height(12.dp))
    BackupStatus(title, dot)
    Text(detail, Modifier.padding(top = 2.dp), style = Slate.type.small, color = Slate.colors.textSecondary)
    Spacer(Modifier.height(6.dp))
    PillButton("Dismiss", onDismiss, style = PillStyle.Ghost, compact = true)
}

@Composable
private fun BackupStatus(title: String, dot: Color?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (dot != null) {
            Box(Modifier.size(8.dp).background(dot, CircleShape))
            Spacer(Modifier.width(10.dp))
        }
        Text(title, style = Slate.type.bodyStrong)
    }
}
