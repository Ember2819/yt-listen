package dev.ytlisten.ui.settings

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import dev.ytlisten.ui.components.MinTouch
import dev.ytlisten.ui.components.tonal
import dev.ytlisten.ui.theme.Motion
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ytlisten.LauncherIcon
import dev.ytlisten.R
import dev.ytlisten.core.AudioQuality
import dev.ytlisten.core.ColorPalette
import dev.ytlisten.core.Settings
import dev.ytlisten.core.ThemeMode
import dev.ytlisten.core.WallpaperStyle
import dev.ytlisten.playback.HapticBass
import dev.ytlisten.ui.common.LocalApp
import dev.ytlisten.ui.common.LocalBottomInset
import dev.ytlisten.ui.common.LocalNav
import dev.ytlisten.ui.common.NotificationPermission
import dev.ytlisten.ui.common.OnReselect
import dev.ytlisten.ui.common.depsViewModel
import dev.ytlisten.ui.common.formatBytes
import dev.ytlisten.ui.common.plural
import dev.ytlisten.ui.common.rememberHaptics
import dev.ytlisten.ui.components.ConfirmDialog
import dev.ytlisten.ui.components.Hairline
import dev.ytlisten.ui.components.NameDialog
import dev.ytlisten.ui.components.PillButton
import dev.ytlisten.ui.components.PillStyle
import dev.ytlisten.ui.components.ScreenHeader
import dev.ytlisten.ui.components.SectionHeader
import dev.ytlisten.ui.components.SegmentedTabs
import dev.ytlisten.ui.components.SlateSheet
import dev.ytlisten.ui.components.SlateToggle
import dev.ytlisten.ui.components.tappable
import dev.ytlisten.ui.dither.ditherScrollEdges
import dev.ytlisten.ui.server.ServerStatus
import dev.ytlisten.ui.theme.LocalReduceMotion
import dev.ytlisten.ui.theme.LocalWallpaper
import dev.ytlisten.ui.theme.rememberPreset
import dev.ytlisten.ui.theme.Radius
import dev.ytlisten.ui.theme.Slate
import dev.ytlisten.ui.theme.blackened
import dev.ytlisten.ui.theme.label
import dev.ytlisten.ui.theme.isBright
import dev.ytlisten.ui.theme.variant
import kotlin.math.roundToInt

private const val UPDATES_TITLE = "Updates"

@Composable
fun SettingsScreen(updatesFocusRequest: String? = null, onUpdatesFocused: (String) -> Unit = {}) {
    val model = depsViewModel { deps, app -> SettingsViewModel(deps, app, updatesFocusRequest) }
    val settings by model.settings.collectAsStateWithLifecycle()
    val storage by model.storage.collectAsStateWithLifecycle()
    val haptics = rememberHaptics()
    val context = LocalContext.current
    val app = LocalApp.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) app.perform("Couldn’t open that image. Try another photo.") {
            app.wallpaper.replace(context.applicationContext, uri)
            model.update { it.copy(wallpaperStyle = WallpaperStyle.PHOTO) }
        }
    }
    val update by model.update.collectAsStateWithLifecycle()
    val backup = app.backup
    val resolver = context.applicationContext.contentResolver
    val backupState by backup.state.collectAsStateWithLifecycle()
    var backupPickerOpen by rememberSaveable { mutableStateOf(false) }
    val exportContract = remember { ActivityResultContracts.CreateDocument(LibraryTransfer.EXPORT_TYPE) }
    val importContract = remember { ActivityResultContracts.OpenDocument() }
    val exportPicker = rememberLauncherForActivityResult(exportContract) { uri ->
        backupPickerOpen = false
        if (uri != null) backup.export(resolver, uri)
    }
    val importPicker = rememberLauncherForActivityResult(importContract) { uri ->
        backupPickerOpen = false
        if (uri != null) backup.pickedImport(resolver, uri)
    }
    fun launchBackupPicker(failureMessage: String, launch: () -> Unit) {
        if (backupPickerOpen || !backup.state.value.canPick) return
        backupPickerOpen = true
        runCatching(launch).onFailure {
            backupPickerOpen = false
            app.message(failureMessage)
        }
    }

    var editingPiped by rememberSaveable { mutableStateOf(false) }
    var editingRepo by rememberSaveable { mutableStateOf(false) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    var license by rememberSaveable { mutableStateOf(false) }
    var confirmDisconnect by rememberSaveable { mutableStateOf(false) }
    val server by model.server.collectAsStateWithLifecycle()
    val bottom = LocalBottomInset.current
    val nav = LocalNav.current
    val canVibrate = remember(context) { HapticBass.isAvailable(context) }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Settings", large = true)
        val current = settings ?: return@Column
        fun set(transform: (Settings) -> Settings) {
            model.update(transform)
        }
        val scroll = rememberLazyListState()
        OnReselect(3) { scroll.animateScrollToItem(0) }
        val sections = buildList<SettingsItem> {
            group("Appearance", first = true) {
                Column(Modifier.padding(horizontal = Inset).padding(top = 8.dp, bottom = 6.dp)) {
                    Text("Theme", style = Slate.type.bodyStrong)
                    Spacer(Modifier.height(4.dp))
                    Segments(listOf("System", "Light", "Dark", "Black"), current.themeMode.ordinal) { index ->
                        set { it.copy(themeMode = ThemeMode.entries[index]) }
                    }
                }
                LauncherIconSetting()
                PalettePicker(current.palette, current.themeMode) { palette ->
                    haptics.tick()
                    set { it.copy(palette = palette) }
                }
                WallpaperSetting(
                    current.wallpaperStyle, current.wallpaperBlur,
                    select = { style -> set { it.copy(wallpaperStyle = style) } },
                    choose = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    remove = {
                        app.perform("Couldn’t remove the wallpaper") {
                            app.wallpaper.replace(context.applicationContext, null)
                            model.update { it.copy(wallpaperStyle = WallpaperStyle.NONE) }
                        }
                    },
                    onBlur = { blur -> set { it.copy(wallpaperBlur = blur) } },
                )
                ToggleRow(
                    "Audio visualizer",
                    if (LocalReduceMotion.current) "Paused while Android animations are off."
                    else "Show the live audio spectrum in Now playing.",
                    current.visualizer,
                ) { on -> set { it.copy(visualizer = on) } }
                ToggleRow(
                    "Dither accents",
                    if (current.ditherAccents && current.ditherIntensity == 0f) "Raise Dither intensity below to view the effects."
                    else "Add pixel shading/dither to Now playing, progress bars and scrolling edges.",
                    current.ditherAccents,
                ) { on -> set { it.copy(ditherAccents = on) } }
                DitherSetting(current.ditherIntensity) { value -> set { it.copy(ditherIntensity = value) } }
            }
            group("Downloads") {
                ToggleRow("Download on Wi-Fi only", "Waits for an unmetered network.", current.downloadOnWifiOnly) { on ->
                    set { it.copy(downloadOnWifiOnly = on) }
                }
                Column(Modifier.padding(horizontal = Inset, vertical = 10.dp)) {
                    Text("Audio quality", style = Slate.type.bodyStrong)
                    Text(
                        when (current.audioQuality) {
                            AudioQuality.BEST -> "The highest quality on offer. Largest files."
                            AudioQuality.BALANCED -> "Good sound at a moderate size."
                            AudioQuality.DATA_SAVER -> "Smallest files, for tight storage or data."
                        },
                        Modifier.padding(top = 2.dp),
                        style = Slate.type.small,
                        color = Slate.colors.textSecondary,
                    )
                    Spacer(Modifier.height(6.dp))
                    Segments(
                        listOf("Best", "Balanced", "Data saver"),
                        current.audioQuality.ordinal,
                    ) { index ->
                        haptics.tick()
                        set { it.copy(audioQuality = AudioQuality.entries[index]) }
                    }
                }
            }
            group("Listening") {
                ValueRow("Listening stats", "Minutes listened, streaks and your top tracks.", nav::openStats, chevron = true)
            }
            group("Playback") {
                ToggleRow("Skip silence", "Jumps over quiet gaps.", current.skipSilence) { on -> set { it.copy(skipSilence = on) } }
                ToggleRow("Normalize volume", "Evens out loud and quiet tracks.", current.normalizeVolume) { on ->
                    set { it.copy(normalizeVolume = on) }
                }
                ToggleRow("Loop playlists", "Starts again from the first track when the queue ends.", current.loopQueue) { on ->
                    set { it.copy(loopQueue = on) }
                }
                if (canVibrate) {
                    ToggleRow(
                        "Haptic bass",
                        "Pulses your phone with the kick drum and bass, at your media vibration strength.",
                        current.hapticBass,
                    ) { on -> set { it.copy(hapticBass = on) } }
                }
            }
            group("Sources") {
                ToggleRow("yt-dlp fallback", "Tries yt-dlp when the faster sources fail.", current.enableYtDlpFallback) { on ->
                    set { it.copy(enableYtDlpFallback = on) }
                }
                ValueRow(
                    "Piped instance",
                    current.pipedInstance ?: "Chosen automatically",
                    { editingPiped = true },
                )
            }
            group("Navidrome") {
                when (val s = server) {
                    is ServerStatus.Connected -> {
                        ValueRow("Browse ${s.server.name}", "Signed in as ${s.server.user}. Songs stream from the server.", nav::openServer, chevron = true)
                        ValueRow("Disconnect", "Signs out of the server. Songs you added to your library stay.", { confirmDisconnect = true })
                    }
                    else -> ValueRow(
                        "Connect a server",
                        "Stream your own music from Navidrome or any Subsonic server, with nothing stored on this phone.",
                        nav::openServer,
                        chevron = true,
                    )
                }
            }
            group("Storage") {
                Row(Modifier.fillMaxWidth().padding(horizontal = Inset, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        // The figure in mono, its unit set smaller in sans on the same baseline.
                        val size = formatBytes(storage.bytes)
                        Row {
                            Text(
                                size.substringBeforeLast(' '),
                                Modifier.alignByBaseline(),
                                style = Slate.type.monoLarge.copy(fontSize = Slate.type.display.fontSize),
                            )
                            if (' ' in size) {
                                Spacer(Modifier.width(6.dp))
                                Text(size.substringAfterLast(' '), Modifier.alignByBaseline(), style = Slate.type.title, color = Slate.colors.textSecondary)
                            }
                        }
                        Text(
                            plural(storage.downloaded.size, "downloaded track"),
                            style = Slate.type.small,
                            color = Slate.colors.textSecondary,
                        )
                    }
                    PillButton("Clear downloads", { confirmClear = true }, style = PillStyle.Danger, enabled = storage.downloaded.isNotEmpty())
                }
            }
            group("Library backup") {
                LibraryBackupContent(
                    state = backupState,
                    pickerOpen = backupPickerOpen,
                    onExport = {
                        launchBackupPicker("No file manager to save with") {
                            exportPicker.launch(backup.suggestedFileName())
                        }
                    },
                    onImport = {
                        launchBackupPicker("No file manager to open with") {
                            importPicker.launch(LibraryTransfer.IMPORT_TYPES)
                        }
                    },
                    onDismiss = backup::dismiss,
                )
            }
            group(UPDATES_TITLE) {
                val repo = model.effectiveRepo(current)
                UpdateStatusCard(
                    state = update,
                    repo = repo,
                    onCheck = model::checkForUpdates,
                    onInstall = model::install,
                    onDismiss = model::dismissUpdate,
                    onEditRepo = { editingRepo = true },
                )
                ValueRow("Current version", "The version installed on this device.", null, trailing = model.currentVersion)
                ValueRow(
                    "GitHub repository",
                    when {
                        current.updateRepo != null -> repo ?: current.updateRepo
                        repo != null -> "$repo (default)"
                        else -> "Not set. Tap to add one."
                    },
                    { editingRepo = true },
                )
                ToggleRow("Check automatically", "Looks for a new release once a day and notifies you.", current.autoCheckUpdates) { on ->
                    set { it.copy(autoCheckUpdates = on) }
                }
                ToggleRow("Include pre-releases", "Offers beta and release-candidate builds too.", current.includePrereleases) { on ->
                    set { it.copy(includePrereleases = on) }
                    model.dismissUpdate()
                }
            }
            add(SettingsItem("notifications") { NotificationRow() })
            group("About") {
                val version = remember {
                    runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "—"
                }
                ValueRow("Listen", "No account, no API keys. Audio stays on this device.", null, trailing = version)
                ValueRow("Typefaces", "Geist and Geist Mono, SIL Open Font License 1.1", { license = true })
            }
        }
        LazyColumn(Modifier.fillMaxSize().ditherScrollEdges(scroll), state = scroll, contentPadding = PaddingValues(bottom = bottom + 16.dp)) {
            items(sections, key = { it.key }) { it.content() }
        }
        val updatesIndex = sections.indexOfFirst { it.key == UPDATES_TITLE }
        LaunchedEffect(updatesFocusRequest, updatesIndex) {
            if (updatesFocusRequest != null && updatesIndex >= 0) {
                model.onUpdatesFocusRequested(updatesFocusRequest)
                scroll.scrollToItem(updatesIndex)
                onUpdatesFocused(updatesFocusRequest)
            }
        }
    }

    if (editingPiped) {
        NameDialog(
            title = "Piped instance",
            confirmLabel = "Save",
            initial = settings?.pipedInstance.orEmpty(),
            placeholder = "https://pipedapi.example.org",
            allowEmpty = true,
            hint = "Leave empty to choose automatically.",
            error = { if (it.isEmpty() || (it.startsWith("https://") && it.length > 11 && ' ' !in it)) null else "Enter a full https:// address." },
            onConfirm = { value -> model.update { it.copy(pipedInstance = value.trimEnd('/').ifBlank { null }) } },
            onDismiss = { editingPiped = false },
        )
    }
    if (editingRepo) {
        NameDialog(
            title = "Update repository",
            confirmLabel = "Save",
            initial = settings?.updateRepo.orEmpty(),
            placeholder = "owner/repo",
            allowEmpty = true,
            hint = "A public GitHub repo or link. Only releases signed like this app will install. Leave empty for the default.",
            error = { if (it.isBlank() || model.parseRepo(it) != null) null else "Enter owner/repo or a github.com link." },
            onConfirm = model::setUpdateRepo,
            onDismiss = { editingRepo = false },
        )
    }
    if (confirmDisconnect) {
        ConfirmDialog(
            "Disconnect from the server?",
            "Streaming from this server will stop. Downloaded songs will stay on this device and play offline.",
            "Disconnect",
            model::disconnectServer,
            { confirmDisconnect = false },
            danger = true,
        )
    }
    (backupState as? BackupState.ConfirmImport)?.let { pending ->
        val importServer = (server as? ServerStatus.Connected)?.server
        var linkOlder by remember(pending.uri, importServer) { mutableStateOf(false) }
        ConfirmDialog(
            "Import library?",
            listOfNotNull(pending.name, IMPORT_CONSEQUENCES).joinToString("\n\n"),
            "Import",
            { backup.confirmImport(resolver, pending.uri, importServer.takeIf { linkOlder }) },
            { backup.closeConfirmation(pending.uri) },
            options = {
                if (importServer != null) {
                    ToggleRow(
                        "Link older songs",
                        "Only turn this on if all new songs without an account came from ${importServer.user} on ${importServer.url}.",
                        linkOlder,
                    ) { linkOlder = it }
                }
            },
        )
    }
    if (confirmClear) {
        ConfirmDialog(
            "Clear all downloads?",
            "This deletes the audio for ${plural(storage.downloaded.size, "downloaded track")}. They stay in your library and stream until you download them again.",
            "Clear",
            model::clearDownloads,
            { confirmClear = false },
            danger = true,
        )
    }
    if (license) {
        val text = remember { context.resources.openRawResource(R.raw.font_license_ofl).bufferedReader().use { it.readText() } }
        SlateSheet({ license = false }) { _ ->
            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).navigationBarsPadding().padding(bottom = 24.dp)) {
                Text(text, style = Slate.type.monoSmall, color = Slate.colors.textSecondary)
            }
        }
    }
}

private class SettingsItem(val key: String, val content: @Composable () -> Unit)

private fun MutableList<SettingsItem>.group(title: String, first: Boolean = false, content: @Composable () -> Unit) {
    add(SettingsItem(title) {
        Column { SettingsGroup(title, first, content) }
    })
}

/** Where text and controls start inside a settings card. */
private val Inset = 16.dp

/**
 * A titled card of settings. The title sits on the screen's left rail with the page title; the card is a
 * plain tinted surface, with no outline, so the rows inside carry the detail.
 */
@Composable
private fun SettingsGroup(title: String, first: Boolean, content: @Composable () -> Unit) {
    val colors = Slate.colors
    val shape = RoundedCornerShape(Radius.l)
    Text(
        title,
        Modifier
            .padding(start = 20.dp, end = 20.dp, top = if (first) 4.dp else 28.dp, bottom = 10.dp)
            .semantics { heading() },
        style = Slate.type.title,
        color = colors.text,
    )
    Column(
        Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(if (colors.isDark) colors.surface else colors.raised)
            .padding(vertical = 6.dp),
    ) { content() }
}

@Composable
private fun RowText(title: String, detail: String, modifier: Modifier = Modifier, detailLines: Int = Int.MAX_VALUE) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = Slate.type.bodyStrong, color = Slate.colors.text)
        Text(detail, style = Slate.type.small, color = Slate.colors.textSecondary, maxLines = detailLines, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ToggleRow(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val haptics = rememberHaptics()
    val toggle: (Boolean) -> Unit = {
        haptics.toggle(it)
        onChange(it)
    }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .tappable({ toggle(!checked) }, scale = 0.99f, role = Role.Switch)
            .semantics { toggleableState = ToggleableState(checked) }
            .padding(start = Inset, end = 8.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowText(title, detail, Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        SlateToggle(checked, null)
    }
}

/** A setting that shows a value or opens something. [chevron] marks one that leads to another screen. */
@Composable
private fun ValueRow(title: String, detail: String, onClick: (() -> Unit)?, trailing: String? = null, chevron: Boolean = false) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .then(if (onClick != null) Modifier.tappable(onClick, scale = 0.99f, role = Role.Button) else Modifier)
            .padding(start = Inset, end = if (chevron) 10.dp else Inset, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowText(title, detail, Modifier.weight(1f), detailLines = 2)
        if (trailing != null) {
            Spacer(Modifier.width(16.dp))
            Text(trailing, style = Slate.type.mono, color = Slate.colors.textSecondary)
        }
        if (chevron) {
            Spacer(Modifier.width(8.dp))
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.size(22.dp), tint = Slate.colors.textTertiary)
        }
    }
}

@Composable
private fun Segments(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    SegmentedTabs(labels, selected, onSelect, inset = 0.dp)
}

@Composable
private fun LauncherIconSetting() {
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
private fun PalettePicker(selected: ColorPalette, mode: ThemeMode, onSelect: (ColorPalette) -> Unit) {
    val colors = Slate.colors
    Column(Modifier.padding(horizontal = 16.dp)) {
        Text("Palette", style = Slate.type.bodyStrong)
        ColorPalette.entries.partition { !it.isBright }.toList().zip(listOf("Muted", "Bright")).forEach { (group, title) ->
            Text(title, Modifier.padding(top = 10.dp, bottom = 8.dp), style = Slate.type.small, color = colors.textSecondary)
            group.chunked(3).forEach { row ->
                Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { palette ->
                        val swatch = palette.variant(colors.isDark).let { if (mode == ThemeMode.BLACK) it.blackened() else it }
                        PaletteTile(palette.label, swatch, palette == selected, Modifier.weight(1f)) { onSelect(palette) }
                    }
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun PaletteTile(
    label: String,
    swatch: dev.ytlisten.ui.theme.SlateColors,
    active: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(Radius.s)
    val edge by animateColorAsState(if (active) swatch.accent else swatch.hairline, label = "paletteEdge")
    Column(
        modifier.clip(shape).background(swatch.raised)
            .border(if (active) 1.5.dp else Dp.Hairline, edge, shape)
            .tappable(onClick, role = Role.RadioButton)
            .semantics { selected = active }
            .padding(horizontal = 6.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            Box(Modifier.size(13.dp).background(swatch.high, CircleShape))
            Box(Modifier.size(19.dp).background(swatch.accent, CircleShape), contentAlignment = Alignment.Center) {
                if (active) Icon(Icons.Rounded.Check, null, Modifier.size(14.dp), tint = swatch.onAccent)
            }
            Box(Modifier.size(13.dp).background(swatch.textSecondary, CircleShape))
        }
        Spacer(Modifier.height(5.dp))
        Text(label, style = Slate.type.small, color = swatch.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun WallpaperSetting(
    style: WallpaperStyle,
    blur: Float,
    select: (WallpaperStyle) -> Unit,
    choose: () -> Unit,
    remove: () -> Unit,
    onBlur: (Float) -> Unit,
) {
    val wallpaper = LocalApp.current.wallpaper
    val photo = wallpaper.source
    val active = if (style == WallpaperStyle.PHOTO && photo == null) WallpaperStyle.NONE else style
    val preview = LocalWallpaper.current
    val colors = Slate.colors
    val shape = RoundedCornerShape(Radius.s)
    Column(Modifier.padding(horizontal = Inset, vertical = 10.dp)) {
        Text("Wallpaper", style = Slate.type.bodyStrong)
        Spacer(Modifier.height(10.dp))
        WallpaperStyle.entries.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { option ->
                    val selectedOption = option == active
                    val thumbnail = when (option) {
                        WallpaperStyle.NONE -> null
                        WallpaperStyle.PHOTO -> photo?.asImageBitmap()
                        else -> rememberPreset(option, 160)?.asImageBitmap()
                    }
                    val image = if (selectedOption && option != WallpaperStyle.NONE) preview ?: thumbnail else thumbnail
                    val ring by animateColorAsState(if (selectedOption) colors.accent else Color.Transparent, label = "wallpaperRing")
                    Column(Modifier.weight(1f).clip(shape).background(colors.tonal)
                        .border(2.dp, ring, shape)
                        .tappable({
                            if (option == WallpaperStyle.PHOTO && photo == null) choose() else select(option)
                        }, enabled = !wallpaper.busy, role = Role.RadioButton)
                        .semantics { selected = selectedOption },
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(Modifier.fillMaxWidth().height(62.dp).background(colors.high.copy(alpha = 0.6f)), contentAlignment = Alignment.Center) {
                            if (image != null) {
                                Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            } else if (option == WallpaperStyle.NONE || option == WallpaperStyle.PHOTO) {
                                Icon(if (option == WallpaperStyle.NONE) Icons.Rounded.Block else Icons.Rounded.PhotoLibrary,
                                    null, Modifier.size(23.dp), tint = colors.textSecondary)
                            }
                            if (selectedOption) {
                                Icon(Icons.Rounded.Check, null, Modifier.align(Alignment.TopEnd).padding(6.dp)
                                    .size(18.dp).background(colors.accent, CircleShape).padding(2.dp), tint = colors.onAccent)
                            }
                        }
                        Text(if (option == WallpaperStyle.PHOTO && photo == null) "Add photo" else option.label,
                            Modifier.padding(vertical = 6.dp), style = Slate.type.small,
                            color = if (selectedOption) colors.text else colors.textSecondary, maxLines = 1)
                    }
                }
            }
        }
        if (active == WallpaperStyle.PHOTO) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton("Change photo", choose, Modifier.weight(1f), PillStyle.Secondary, loading = wallpaper.busy, compact = true)
                PillButton("Remove", remove, style = PillStyle.Ghost, enabled = !wallpaper.busy, compact = true)
            }
        }
        if (active != WallpaperStyle.NONE) {
            DisposableEffect(wallpaper) { onDispose { wallpaper.previewBlur = null } }
            val amount = wallpaper.previewBlur ?: blur
            val percent = "${(amount * 100).roundToInt()}%"
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Wallpaper blur", Modifier.weight(1f), style = Slate.type.bodyStrong)
                Text(percent, style = Slate.type.mono, color = colors.textSecondary)
            }
            SettingSlider(
                value = amount,
                description = "Wallpaper blur",
                valueText = percent,
                onScrub = { wallpaper.previewBlur = it },
                onSeek = onBlur,
            )
        }
    }
}

@Composable
private fun DitherSetting(saved: Float, onSave: (Float) -> Unit) {
    var local by remember { mutableFloatStateOf(saved) }
    var scrubbing by remember { mutableStateOf(false) }
    LaunchedEffect(saved) { if (!scrubbing) local = saved }
    val colors = Slate.colors
    fun snap(value: Float) = if (value < 0.04f) 0f else value

    val shown = if (snap(local) == 0f) "Off" else "${(local * 100).roundToInt()}%"
    Column(Modifier.padding(horizontal = Inset).padding(top = 6.dp, bottom = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Dither intensity", Modifier.weight(1f), style = Slate.type.bodyStrong)
            Text(shown, style = Slate.type.mono, color = colors.textSecondary)
        }
        SettingSlider(
            value = local,
            description = "Dither intensity",
            valueText = shown,
            onSeek = {
                local = snap(it)
                onSave(snap(it))
            },
            onScrub = {
                scrubbing = it != null
                if (it != null) local = it
            },
        )
    }
}

/**
 * The settings slider: a thick rounded track split by a slim upright handle, the part before it in the
 * accent and the part after it tonal, ending in a small stop dot. The handle thins while it is held.
 * Tap anywhere to jump there, or drag. [onScrub] reports the live value while dragging, then null.
 */
@Composable
private fun SettingSlider(
    value: Float,
    description: String,
    valueText: String,
    onSeek: (Float) -> Unit,
    onScrub: (Float?) -> Unit = {},
) {
    val colors = Slate.colors
    val haptics = rememberHaptics()
    val still = LocalReduceMotion.current
    var dragging by remember { mutableStateOf(false) }
    var held by remember { mutableStateOf(false) }
    var scrub by remember { mutableFloatStateOf(0f) }
    var span by remember { mutableFloatStateOf(1f) }
    var start by remember { mutableFloatStateOf(0f) }
    val seek by rememberUpdatedState(onSeek)
    val scrubbed by rememberUpdatedState(onScrub)
    val current by rememberUpdatedState(value)
    val squeeze by animateFloatAsState(if ((held || dragging) && !still) 1f else 0f, Motion.press(), label = "handle")
    fun toFraction(x: Float) = ((x - start) / span).coerceIn(0f, 1f)
    val drag = rememberDraggableState { delta ->
        scrub = (scrub + delta / span).coerceIn(0f, 1f)
        scrubbed(scrub)
    }
    val active = colors.accent
    val rest = colors.tonal
    val path = remember { Path() }
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(MinTouch)
            .semantics {
                contentDescription = description
                stateDescription = valueText
                progressBarRangeInfo = ProgressBarRangeInfo(current.coerceIn(0f, 1f), 0f..1f)
                setProgress {
                    seek(it.coerceIn(0f, 1f))
                    true
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        held = true
                        tryAwaitRelease()
                        held = false
                    },
                    onTap = {
                        haptics.tick()
                        seek(toFraction(it.x))
                    },
                )
            }
            .draggable(
                drag,
                Orientation.Horizontal,
                onDragStarted = {
                    dragging = true
                    scrub = toFraction(it.x)
                    scrubbed(scrub)
                    haptics.tick()
                },
                onDragStopped = {
                    seek(scrub)
                    scrubbed(null)
                    dragging = false
                    haptics.tick()
                },
            ),
    ) {
        val track = 16.dp.toPx()
        val handleW = (4.dp - 1.5.dp * squeeze).toPx()
        val handleH = 34.dp.toPx()
        val gap = 5.dp.toPx()
        val outer = track / 2f
        val inner = 3.dp.toPx()
        start = 2.dp.toPx()
        span = (size.width - start * 2).coerceAtLeast(1f)
        val f = (if (dragging) scrub else current).coerceIn(0f, 1f)
        val x = start + span * f
        val top = (size.height - track) / 2f
        fun piece(left: Float, right: Float, leftRadius: Float, rightRadius: Float, color: androidx.compose.ui.graphics.Color) {
            val w = right - left
            if (w <= 0.5f) return
            val l = leftRadius.coerceAtMost(w / 2f)
            val r = rightRadius.coerceAtMost(w / 2f)
            path.reset()
            path.addRoundRect(
                RoundRect(
                    left, top, right, top + track,
                    topLeftCornerRadius = CornerRadius(l), bottomLeftCornerRadius = CornerRadius(l),
                    topRightCornerRadius = CornerRadius(r), bottomRightCornerRadius = CornerRadius(r),
                ),
            )
            drawPath(path, color)
        }
        piece(0f, x - gap, outer, inner, active)
        piece(x + gap, size.width, inner, outer, rest)
        // The stop dot marks where the track ends, until the handle reaches it.
        val dot = size.width - outer
        if (dot - x > gap + 4.dp.toPx()) drawCircle(active, 2.dp.toPx(), Offset(dot, size.height / 2f))
        drawRoundRect(
            active,
            Offset(x - handleW / 2f, (size.height - handleH) / 2f),
            Size(handleW, handleH),
            CornerRadius(handleW / 2f),
        )
    }
}

@Composable
private fun NotificationRow() {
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
