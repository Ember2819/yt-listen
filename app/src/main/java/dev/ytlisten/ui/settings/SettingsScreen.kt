package dev.ytlisten.ui.settings

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
import dev.ytlisten.ui.components.Overline
import dev.ytlisten.ui.components.PillButton
import dev.ytlisten.ui.components.PillStyle
import dev.ytlisten.ui.components.ScreenHeader
import dev.ytlisten.ui.components.SectionHeader
import dev.ytlisten.ui.components.SeekBar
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
import dev.ytlisten.ui.theme.variant
import kotlin.math.roundToInt

@Composable
fun SettingsScreen() {
    val model = depsViewModel { deps, app -> SettingsViewModel(deps, app) }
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
    val exportPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(LibraryTransfer.EXPORT_TYPE),
    ) { uri -> if (uri != null) backup.export(resolver, uri) }
    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) backup.pickedImport(resolver, uri)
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
        LazyColumn(Modifier.fillMaxSize().ditherScrollEdges(scroll), state = scroll, contentPadding = PaddingValues(bottom = bottom + 16.dp)) {
            group("Appearance") {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Text("Theme", style = Slate.type.bodyStrong)
                    Segments(listOf("System", "Light", "Dark", "Black"), current.themeMode.ordinal) { index ->
                        set { it.copy(themeMode = ThemeMode.entries[index]) }
                    }
                }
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
                    if (current.ditherAccents && current.ditherIntensity == 0f) "Raise Dither intensity below to see the effects."
                    else "Add pixel shading to Now playing, progress bars and scrolling edges.",
                    current.ditherAccents,
                ) { on -> set { it.copy(ditherAccents = on) } }
                DitherSetting(current.ditherIntensity) { value -> set { it.copy(ditherIntensity = value) } }
            }
            group("Downloads") {
                ToggleRow("Download on Wi-Fi only", "Waits for an unmetered network.", current.downloadOnWifiOnly) { on ->
                    set { it.copy(downloadOnWifiOnly = on) }
                }
                Column(Modifier.padding(horizontal = 20.dp, vertical = 10.dp)) {
                    Text("Audio quality", style = Slate.type.bodyStrong)
                    Text(
                        when (current.audioQuality) {
                            AudioQuality.BEST -> "The highest quality on offer. Largest files."
                            AudioQuality.BALANCED -> "Good sound at a moderate size."
                            AudioQuality.DATA_SAVER -> "Smallest files, for tight storage or data."
                        },
                        style = Slate.type.small,
                        color = Slate.colors.textSecondary,
                    )
                    Spacer(Modifier.height(10.dp))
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
                ValueRow("Listening stats", "Minutes listened, streaks and your top tracks.", nav::openStats, trailing = "›")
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
                        ValueRow("Browse ${s.server.name}", "Signed in as ${s.server.user}. Songs stream from the server.", nav::openServer, trailing = "›")
                        ValueRow("Disconnect", "Signs out of the server. Songs you added to your library stay.", { confirmDisconnect = true })
                    }
                    else -> ValueRow(
                        "Connect a server",
                        "Stream your own music from Navidrome or any Subsonic server, with nothing stored on this phone.",
                        nav::openServer,
                        trailing = "›",
                    )
                }
            }
            group("Storage") {
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(formatBytes(storage.bytes), style = Slate.type.monoLarge.copy(fontSize = Slate.type.display.fontSize))
                        Overline(plural(storage.downloaded.size, "downloaded track"))
                    }
                    PillButton("Clear downloads", { confirmClear = true }, style = PillStyle.Danger, enabled = storage.downloaded.isNotEmpty())
                }
            }
            group("Library backup") {
                LibraryBackupContent(
                    state = backupState,
                    onExport = { runCatching { exportPicker.launch(backup.suggestedFileName()) }.onFailure { app.message("No file manager to save with") } },
                    onImport = { runCatching { importPicker.launch(LibraryTransfer.IMPORT_TYPES) }.onFailure { app.message("No file manager to open with") } },
                    onDismiss = backup::dismiss,
                )
            }
            group("Updates") {
                val repo = model.effectiveRepo(current)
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
                UpdateStatusCard(
                    state = update,
                    repo = repo,
                    onCheck = model::checkForUpdates,
                    onInstall = model::install,
                    onDismiss = model::dismissUpdate,
                    onEditRepo = { editingRepo = true },
                )
                ToggleRow("Check automatically", "Looks for a new release once a day and notifies you.", current.autoCheckUpdates) { on ->
                    set { it.copy(autoCheckUpdates = on) }
                }
                ToggleRow("Include pre-releases", "Offers beta and release-candidate builds too.", current.includePrereleases) { on ->
                    set { it.copy(includePrereleases = on) }
                    model.dismissUpdate()
                }
            }
            item("notifications") { NotificationRow() }
            group("About") {
                val version = remember {
                    runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "—"
                }
                ValueRow("Listen", "No account, no API keys. Audio stays on this device.", null, trailing = version)
                ValueRow("Typefaces", "Geist and Geist Mono, SIL Open Font License 1.1", { license = true })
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
            "Its songs stop playing until you connect again. Songs you added to your library stay downloaded.",
            "Disconnect",
            model::disconnectServer,
            { confirmDisconnect = false },
            danger = true,
        )
    }
    (backupState as? BackupState.ConfirmImport)?.let { pending ->
        ConfirmDialog(
            "Import library?",
            listOfNotNull(pending.name, IMPORT_CONSEQUENCES).joinToString("\n\n"),
            "Import",
            { backup.confirmImport(resolver) },
            backup::dismiss,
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

private fun LazyListScope.group(title: String, content: @Composable () -> Unit) = item(title) {
    Column { SettingsGroup(title, content) }
}

@Composable
private fun SettingsGroup(title: String, content: @Composable () -> Unit) {
    val colors = Slate.colors
    val shape = RoundedCornerShape(Radius.m)
    SectionHeader(title, Modifier.padding(top = 4.dp))
    Column(
        Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surface)
            .border(Dp.Hairline, colors.hairline, shape)
            .padding(vertical = 6.dp),
    ) { content() }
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
            .padding(start = 18.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = Slate.type.bodyStrong)
            Text(detail, style = Slate.type.small, color = Slate.colors.textSecondary)
        }
        Spacer(Modifier.width(16.dp))
        SlateToggle(checked, null)
    }
}

@Composable
private fun ValueRow(title: String, detail: String, onClick: (() -> Unit)?, trailing: String? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .then(if (onClick != null) Modifier.tappable(onClick, scale = 0.99f, role = Role.Button) else Modifier)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = Slate.type.bodyStrong)
            Text(detail, style = Slate.type.small, color = Slate.colors.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (trailing != null) {
            Spacer(Modifier.width(16.dp))
            Text(trailing, style = Slate.type.mono, color = Slate.colors.textSecondary)
        }
    }
}

@Composable
private fun Segments(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    SegmentedTabs(labels, selected, onSelect, inset = 0.dp)
}

@Composable
private fun PalettePicker(selected: ColorPalette, mode: ThemeMode, onSelect: (ColorPalette) -> Unit) {
    val colors = Slate.colors
    Column(Modifier.padding(horizontal = 16.dp)) {
        Text("Palette", style = Slate.type.bodyStrong)
        Spacer(Modifier.height(10.dp))
        ColorPalette.entries.chunked(3).forEach { row ->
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
    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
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
                    Column(Modifier.weight(1f).clip(shape).background(colors.raised)
                        .border(if (selectedOption) 1.5.dp else Dp.Hairline,
                            if (selectedOption) colors.accent else colors.hairline, shape)
                        .tappable({
                            if (option == WallpaperStyle.PHOTO && photo == null) choose() else select(option)
                        }, enabled = !wallpaper.busy, role = Role.RadioButton)
                        .semantics { selected = selectedOption },
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(Modifier.fillMaxWidth().height(62.dp).background(colors.high), contentAlignment = Alignment.Center) {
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
                            Modifier.padding(vertical = 5.dp), style = Slate.type.small, maxLines = 1)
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
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Wallpaper blur", Modifier.weight(1f), style = Slate.type.bodyStrong)
                Text("${(amount * 100).roundToInt()}%", style = Slate.type.mono, color = colors.textSecondary)
            }
            SeekBar(
                fraction = { amount }, description = "Wallpaper blur",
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

    Column(Modifier.padding(horizontal = 18.dp, vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Dither intensity", Modifier.weight(1f), style = Slate.type.bodyStrong)
            Text(
                if (snap(local) == 0f) "Off" else "${(local * 100).roundToInt()}%",
                style = Slate.type.mono,
                color = colors.textSecondary,
            )
        }
        SeekBar(
            fraction = { local },
            onSeek = {
                local = snap(it)
                onSave(snap(it))
            },
            onScrub = {
                scrubbing = it != null
                if (it != null) local = it
            },
            description = "Dither intensity",
            modifier = Modifier.padding(horizontal = 0.dp),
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
