package dev.ytlisten.ui.settings

import android.content.Intent
import android.net.Uri
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ytlisten.core.AppUpdate
import dev.ytlisten.core.UpdateState
import dev.ytlisten.ui.common.formatBytes
import dev.ytlisten.ui.components.PillButton
import dev.ytlisten.ui.components.PillStyle
import dev.ytlisten.ui.components.tappable
import dev.ytlisten.ui.dither.DitherProgressBar
import dev.ytlisten.ui.theme.Radius
import dev.ytlisten.ui.theme.Slate
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

/** The update status card: check, what's new, download progress, install permission and errors. */
@Composable
internal fun UpdateStatusCard(
    state: UpdateState,
    repo: String?,
    onCheck: () -> Unit,
    onInstall: (AppUpdate) -> Unit,
    onDismiss: () -> Unit,
    onEditRepo: () -> Unit,
) {
    val colors = Slate.colors
    val context = LocalContext.current
    val shape = RoundedCornerShape(Radius.m)
    // A well set into the settings card (the page colour showing through), not a card on a card.
    Column(
        Modifier
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(colors.bg)
            .animateContentSize()
            .padding(16.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        if (repo == null) {
            Status("No update source", "Add the GitHub repository that publishes Listen releases.", dot = null)
            Spacer(Modifier.height(14.dp))
            PillButton("Add repository", onEditRepo, style = PillStyle.Secondary, compact = true)
            return@Column
        }
        when (state) {
            UpdateState.Idle -> {
                Status("Not checked yet", "Releases from $repo", dot = null)
                Spacer(Modifier.height(14.dp))
                PillButton("Check for updates", onCheck, style = PillStyle.Secondary, compact = true)
            }
            UpdateState.Checking -> {
                Status("Checking…", "Asking GitHub for the newest release of $repo", dot = null)
                Spacer(Modifier.height(14.dp))
                PillButton("Checking", {}, style = PillStyle.Secondary, compact = true, loading = true, enabled = false)
            }
            is UpdateState.UpToDate -> {
                val at = remember(state.checkedAt) { DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(state.checkedAt)) }
                Status("You're up to date", "Checked $repo at $at", dot = colors.positive)
                Spacer(Modifier.height(14.dp))
                PillButton("Check again", onCheck, style = PillStyle.Ghost, compact = true)
            }
            is UpdateState.Available -> {
                ReleaseHeader(state.update)
                Spacer(Modifier.height(14.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PillButton("Download & install", { onInstall(state.update) }, compact = true)
                    PillButton("Later", onDismiss, style = PillStyle.Ghost, compact = true)
                }
                ReleaseNotes(state.update)
            }
            is UpdateState.Downloading -> {
                ReleaseHeader(state.update)
                Spacer(Modifier.height(14.dp))
                DitherProgressBar({ state.progress }, Modifier.fillMaxWidth(), indeterminate = state.progress <= 0f)
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val total = state.update.apkSizeBytes
                    Text(
                        if (total > 0) "${formatBytes((total * state.progress).toLong())} of ${formatBytes(total)}" else "Downloading…",
                        Modifier.weight(1f),
                        style = Slate.type.mono,
                        color = colors.textSecondary,
                    )
                    Text("${(state.progress * 100).roundToInt()}%", style = Slate.type.mono, color = colors.textSecondary)
                }
                Spacer(Modifier.height(12.dp))
                PillButton("Cancel", onDismiss, style = PillStyle.Ghost, compact = true)
            }
            is UpdateState.ReadyToInstall -> {
                ReleaseHeader(state.update)
                Spacer(Modifier.height(10.dp))
                if (state.needsPermission) {
                    InstallPermission(state.update, onInstall, onDismiss)
                } else {
                    Text(
                        "Downloaded and verified. Confirm the install in the system prompt. Listen will restart on the new version.",
                        style = Slate.type.small,
                        color = colors.textTertiary,
                    )
                    Spacer(Modifier.height(14.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PillButton("Install", { onInstall(state.update) }, compact = true)
                        PillButton("Later", onDismiss, style = PillStyle.Ghost, compact = true)
                    }
                }
            }
            is UpdateState.Failed -> {
                Status("Update problem", state.message, dot = colors.danger)
                Spacer(Modifier.height(14.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PillButton("Try again", onCheck, style = PillStyle.Secondary, compact = true)
                    PillButton("Dismiss", onDismiss, style = PillStyle.Ghost, compact = true)
                }
            }
        }
        val update = (state as? UpdateState.Available)?.update
        if (update != null && update.htmlUrl.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                "View release on GitHub",
                Modifier
                    .tappable({ runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(update.htmlUrl))) } }, role = Role.Button)
                    .padding(vertical = 8.dp),
                style = Slate.type.small,
                color = colors.accent,
            )
        }
    }
}

@Composable
private fun InstallPermission(update: AppUpdate, onInstall: (AppUpdate) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var unavailable by remember(update) { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (context.packageManager.canRequestPackageInstalls()) onInstall(update)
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
                if (context.packageManager.canRequestPackageInstalls()) {
                    onInstall(update)
                } else {
                    val intent = Intent(AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                    unavailable = runCatching { permission.launch(intent) }.isFailure
                }
            },
            compact = true,
        )
        PillButton("Later", onDismiss, style = PillStyle.Ghost, compact = true)
    }
}

@Composable
private fun Status(title: String, detail: String, dot: androidx.compose.ui.graphics.Color?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (dot != null) {
            Box(Modifier.size(8.dp).background(dot, CircleShape))
            Spacer(Modifier.width(10.dp))
        }
        Text(title, style = Slate.type.bodyStrong)
    }
    Text(detail, Modifier.padding(top = 2.dp), style = Slate.type.small, color = Slate.colors.textTertiary)
}

@Composable
private fun ReleaseHeader(update: AppUpdate) {
    val colors = Slate.colors
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).background(colors.accent, CircleShape))
        Spacer(Modifier.width(10.dp))
        Text("Update available", style = Slate.type.overline, color = colors.accent)
    }
    Spacer(Modifier.height(6.dp))
    Text(update.title.ifBlank { "Listen ${update.versionName}" }, style = Slate.type.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
    val published = remember(update.publishedAt) {
        update.publishedAt.takeIf { it > 0 }?.let { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(it)) }
    }
    Text(
        listOfNotNull("v${update.versionName}", published, update.apkSizeBytes.takeIf { it > 0 }?.let(::formatBytes)).joinToString(" · "),
        Modifier.padding(top = 2.dp),
        style = Slate.type.mono,
        color = colors.textSecondary,
    )
}

@Composable
private fun ReleaseNotes(update: AppUpdate) {
    val notes = remember(update.notes) { plainReleaseNotes(update.notes) }
    if (notes.isEmpty()) return
    var expanded by rememberSaveable(update.apkUrl, update.apkAssetId) { mutableStateOf(false) }
    var truncated by remember(notes) { mutableStateOf(false) }
    val canToggle = expanded || truncated
    Spacer(Modifier.height(12.dp))
    Text(
        notes,
        modifier = if (canToggle) Modifier.tappable({ expanded = !expanded }, scale = 1f, role = Role.Button) else Modifier,
        style = Slate.type.small,
        color = Slate.colors.textSecondary,
        maxLines = if (expanded) Int.MAX_VALUE else 6,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { if (!expanded) truncated = it.hasVisualOverflow },
    )
    if (canToggle) {
        PillButton(
            if (expanded) "Show less" else "Show all notes",
            { expanded = !expanded },
            style = PillStyle.Ghost,
            compact = true,
        )
    }
}

/** GitHub release markdown as readable plain text: headings, bullets, emphasis, links and images simplified. */
internal fun plainReleaseNotes(markdown: String): String = markdown
    .replace("\r\n", "\n")
    .lines()
    .map { line ->
        var l = line.trimEnd()
        l = l.replace(Regex("^#{1,6}\\s*"), "")
        l = l.replace(Regex("^\\s*[-*+]\\s+"), "•  ")
        l = l.replace(Regex("!\\[[^]]*]\\([^)]*\\)"), "")
        l = l.replace(Regex("\\[([^]]+)]\\([^)]*\\)"), "$1")
        l = l.replace(Regex("(\\*\\*|__|`)"), "")
        l = l.replace(Regex("<!--.*?-->"), "")
        l
    }
    .joinToString("\n")
    .replace(Regex("\n{3,}"), "\n\n")
    .trim()
