package dev.ytlisten.ui.settings

import android.content.Intent
import android.net.Uri
import android.provider.Settings as AndroidSettings
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import design.dither.components.Overline
import design.dither.components.PillButton
import design.dither.components.PillStyle
import design.dither.components.tappable
import design.dither.dither.DitherProgressBar
import design.dither.theme.Dither
import design.dither.theme.Radius
import dev.ytlisten.core.AppUpdate
import dev.ytlisten.core.UpdateState
import dev.ytlisten.ui.common.formatBytes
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
    val colors = Dither.colors
    val context = LocalContext.current
    val shape = RoundedCornerShape(Radius.l)
    Column(
        Modifier
            .padding(horizontal = 20.dp, vertical = 6.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surface)
            .border(Dp.Hairline, colors.hairline, shape)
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
                ReleaseSummary(state.update)
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PillButton("Download & install", { onInstall(state.update) }, compact = true)
                    PillButton("Later", onDismiss, style = PillStyle.Ghost, compact = true)
                }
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
                        style = Dither.type.mono,
                        color = colors.textSecondary,
                    )
                    Text("${(state.progress * 100).roundToInt()}%", style = Dither.type.mono, color = colors.textSecondary)
                }
                Spacer(Modifier.height(12.dp))
                PillButton("Cancel", onDismiss, style = PillStyle.Ghost, compact = true)
            }
            is UpdateState.ReadyToInstall -> {
                ReleaseHeader(state.update)
                Spacer(Modifier.height(10.dp))
                if (state.needsPermission) {
                    InstallPermission(state.update, onInstall)
                } else {
                    Text(
                        "Downloaded and verified. Confirm the install in the system prompt; Listen restarts on the new version.",
                        style = Dither.type.small,
                        color = colors.textTertiary,
                    )
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PillButton("Install", { onInstall(state.update) }, compact = true)
                        PillButton("Later", onDismiss, style = PillStyle.Ghost, compact = true)
                    }
                }
            }
            is UpdateState.Failed -> {
                Status("Update problem", state.message, dot = colors.danger)
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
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
                style = Dither.type.small,
                color = colors.accent,
            )
        }
    }
}

@Composable
private fun InstallPermission(update: AppUpdate, onInstall: (AppUpdate) -> Unit) {
    val context = LocalContext.current
    val focused = LocalWindowInfo.current.isWindowFocused
    var asked by rememberSaveable { mutableStateOf(false) }
    // Back from the system page with the permission granted: carry on with the install.
    LaunchedEffect(focused) {
        if (focused && asked && context.packageManager.canRequestPackageInstalls()) {
            asked = false
            onInstall(update)
        }
    }
    Text(
        "Downloaded and verified. To install it, allow Listen to install apps — Android asks once.",
        style = Dither.type.small,
        color = Dither.colors.textTertiary,
    )
    Spacer(Modifier.height(14.dp))
    PillButton(
        "Allow installs",
        {
            asked = true
            runCatching {
                context.startActivity(
                    Intent(AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")),
                )
            }
        },
        style = PillStyle.Primary,
        compact = true,
    )
}

@Composable
private fun Status(title: String, detail: String, dot: androidx.compose.ui.graphics.Color?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (dot != null) {
            Box(Modifier.size(8.dp).background(dot, CircleShape))
            Spacer(Modifier.width(10.dp))
        }
        Text(title, style = Dither.type.bodyStrong)
    }
    Text(detail, Modifier.padding(top = 2.dp), style = Dither.type.small, color = Dither.colors.textTertiary)
}

@Composable
private fun ReleaseHeader(update: AppUpdate) {
    val colors = Dither.colors
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).background(colors.accent, CircleShape))
        Spacer(Modifier.width(10.dp))
        Overline("Update available", color = colors.accent)
    }
    Spacer(Modifier.height(6.dp))
    Text(update.title.ifBlank { "Listen ${update.versionName}" }, style = Dither.type.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
    val published = remember(update.publishedAt) {
        update.publishedAt.takeIf { it > 0 }?.let { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(it)) }
    }
    Text(
        listOfNotNull("v${update.versionName}", published, update.apkSizeBytes.takeIf { it > 0 }?.let(::formatBytes)).joinToString("  ·  "),
        Modifier.padding(top = 2.dp),
        style = Dither.type.mono,
        color = colors.textSecondary,
    )
}

@Composable
private fun ReleaseSummary(update: AppUpdate) {
    ReleaseHeader(update)
    val notes = remember(update.notes) { plainReleaseNotes(update.notes) }
    if (notes.isEmpty()) return
    var expanded by rememberSaveable(update.versionName) { mutableStateOf(false) }
    Spacer(Modifier.height(12.dp))
    Text(
        notes,
        Modifier.tappable({ expanded = !expanded }, scale = 1f, role = Role.Button),
        style = Dither.type.small,
        color = Dither.colors.textSecondary,
        maxLines = if (expanded) Int.MAX_VALUE else 6,
        overflow = TextOverflow.Ellipsis,
    )
    if (!expanded && notes.lines().size > 6) {
        Text("Show all notes", Modifier.padding(top = 4.dp).tappable({ expanded = true }, role = Role.Button), style = Dither.type.small, color = Dither.colors.accent)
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
