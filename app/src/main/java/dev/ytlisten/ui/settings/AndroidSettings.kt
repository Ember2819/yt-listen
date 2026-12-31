package dev.ytlisten.ui.settings

import android.Manifest
import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import dev.ytlisten.LauncherIcon
import dev.ytlisten.R
import dev.ytlisten.core.AppUpdate
import dev.ytlisten.playback.HapticBass
import dev.ytlisten.ui.common.LocalApp
import dev.ytlisten.ui.common.NotificationPermission
import dev.ytlisten.ui.components.Hairline
import dev.ytlisten.ui.components.PillButton
import dev.ytlisten.ui.components.PillStyle
import dev.ytlisten.ui.theme.Slate
import dev.ytlisten.update.UpdateInstaller

// The phone's half of Settings. DesktopSettings.kt declares the same names for the desktop build.

internal const val DEVICE = "phone"
internal const val REDUCED_MOTION_DETAIL = "Paused while Android animations are off."
internal const val AUTO_CHECK_DETAIL = "Looks for a new release once a day and notifies you."
internal const val REPO_TRUST_HINT = "Only releases signed like this app will install."
internal const val UNMETERED_ONLY_TITLE = "Download on Wi-Fi only"
/** Whether the toggle shows before the first support check finishes. */
internal const val UNMETERED_ALWAYS_SUPPORTED = true
internal const val UPDATE_ACTION = "Download & install"
internal const val SHOW_RELEASE_LINK = true

internal fun Bitmap.toPreview(): ImageBitmap = asImageBitmap()

internal fun canVibrateWithBass(context: Context): Boolean = HapticBass.isAvailable(context)

internal fun fontLicense(context: Context): String =
    context.resources.openRawResource(R.raw.font_license_ofl).bufferedReader().use { it.readText() }

private data class UriBackupDocument(private val resolver: ContentResolver, private val uri: Uri) : BackupDocument {
    override fun displayName(): String? =
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    override fun openInput() = resolver.openInputStream(uri)
    override fun openOutput() = resolver.openOutputStream(uri, "wt")
    override fun discard() {
        DocumentsContract.deleteDocument(resolver, uri)
    }
}

@Composable
internal fun rememberWallpaperPicker(onPicked: (Uri) -> Unit, onFailure: () -> Unit): () -> Unit {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) onPicked(uri)
    }
    return {
        runCatching { launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
            .onFailure { onFailure() }
    }
}

/** Asks where to save, given a suggested file name. [onPicked] gets null when the listener backs out. */
@Composable
internal fun rememberExportPicker(onPicked: (BackupDocument?) -> Unit, onFailure: () -> Unit): (String) -> Unit {
    val resolver = LocalContext.current.applicationContext.contentResolver
    // Avoid providers appending .gz to a .listen name.
    val contract = remember { ActivityResultContracts.CreateDocument("application/octet-stream") }
    val launcher = rememberLauncherForActivityResult(contract) { uri ->
        onPicked(uri?.let { UriBackupDocument(resolver, it) })
    }
    return { name -> runCatching { launcher.launch(name) }.onFailure { onFailure() } }
}

@Composable
internal fun rememberImportPicker(onPicked: (BackupDocument?) -> Unit, onFailure: () -> Unit): () -> Unit {
    val resolver = LocalContext.current.applicationContext.contentResolver
    val contract = remember { ActivityResultContracts.OpenDocument() }
    val launcher = rememberLauncherForActivityResult(contract) { uri ->
        onPicked(uri?.let { UriBackupDocument(resolver, it) })
    }
    // Any type: the system doesn't know `.listen`, so filtering by MIME would hide the file.
    return { runCatching { launcher.launch(arrayOf("*/*")) }.onFailure { onFailure() } }
}

@Composable
internal fun LauncherIconSetting() {
    val context = LocalContext.current
    val app = LocalApp.current
    val preview = LocalInspectionMode.current
    var current by remember(context, preview) {
        mutableStateOf(if (preview) LauncherIcon.DEFAULT else LauncherIcon.current(context))
    }
    Column(Modifier.padding(horizontal = Inset).padding(top = 8.dp, bottom = 6.dp)) {
        Text("App icon", style = Slate.type.bodyStrong)
        Spacer(Modifier.height(4.dp))
        Segments(LauncherIcon.entries.map { it.label }, current.ordinal) { index ->
            val icon = LauncherIcon.entries[index]
            runCatching { if (!preview) icon.select(context) }
                .onSuccess { current = icon }
                .onFailure { app.message("Couldn’t change the app icon") }
        }
    }
}

@Composable
internal fun PlatformSettingsRows() {
    if (!NotificationPermission.relevant) return
    val context = LocalContext.current
    val focused = LocalWindowInfo.current.isWindowFocused
    var granted by remember { mutableStateOf(NotificationPermission.granted(context)) }
    LaunchedEffect(focused) { granted = NotificationPermission.granted(context) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok
        // Once the system stops showing the prompt, the settings page is the only way in.
        if (!ok) NotificationPermission.openSystemSettings(context)
    }
    if (granted) return
    Hairline(Modifier.padding(top = 14.dp))
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Notifications are off", style = Slate.type.bodyStrong)
            Text("Needed for playback controls and download progress.", style = Slate.type.small, color = Slate.colors.textSecondary)
        }
        Spacer(Modifier.width(12.dp))
        PillButton("Allow", { launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }, style = PillStyle.Secondary)
    }
}

@Composable
internal fun InstallPermission(update: AppUpdate, onInstall: (AppUpdate) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var unavailable by remember(update) { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (UpdateInstaller.canInstall(context)) onInstall(update)
    }
    Text(
        if (unavailable) "Couldn't open Android settings. Search for “Install unknown apps” in Settings and allow Listen."
        else "Downloaded and verified. To install it, allow Listen to install apps.",
        style = Slate.type.small,
        color = Slate.colors.textTertiary,
    )
    Spacer(Modifier.height(14.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        PillButton(
            "Allow installs",
            {
                if (UpdateInstaller.canInstall(context)) {
                    onInstall(update)
                } else {
                    unavailable = runCatching { permission.launch(UpdateInstaller.permissionSettingsIntent(context)) }.isFailure
                }
            },
            compact = true,
        )
        PillButton("Later", onDismiss, style = PillStyle.Ghost, compact = true)
    }
}
