package dev.ytlisten.ui.share

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ytlisten.core.ChannelItem
import dev.ytlisten.core.SearchItem
import dev.ytlisten.core.VideoItem
import dev.ytlisten.ui.common.LocalApp
import dev.ytlisten.ui.common.LocalDeps
import dev.ytlisten.ui.common.LocalNav
import dev.ytlisten.ui.common.LinkState
import dev.ytlisten.ui.common.asStreamTrack
import dev.ytlisten.ui.common.formatCount
import dev.ytlisten.ui.common.formatDuration
import dev.ytlisten.ui.common.formatTotal
import dev.ytlisten.ui.common.plural
import dev.ytlisten.ui.components.Artwork
import dev.ytlisten.ui.components.Avatar
import dev.ytlisten.ui.components.PillStyle
import dev.ytlisten.ui.components.DurationBadge
import dev.ytlisten.ui.components.ErrorState
import dev.ytlisten.ui.components.Overline
import dev.ytlisten.ui.components.SectionHeader
import dev.ytlisten.ui.components.SkeletonBlock
import dev.ytlisten.ui.components.PillButton
import dev.ytlisten.ui.components.SlateSheet
import dev.ytlisten.ui.components.rememberInLibrary
import dev.ytlisten.ui.components.videoMeta
import dev.ytlisten.ui.dither.rememberShimmerPhase
import dev.ytlisten.ui.library.PlaylistArt
import dev.ytlisten.ui.theme.Motion
import dev.ytlisten.ui.theme.Radius
import dev.ytlisten.ui.theme.Slate

/** What a shared or pasted link points to, with the obvious next step. */
@Composable
fun SharedLinkSheet() {
    val app = LocalApp.current
    val state by app.linkState.collectAsStateWithLifecycle()
    if (state == LinkState.Idle) return
    SlateSheet(app::dismissLink) { close ->
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 18.dp)) {
            SectionHeader("From a link")
            AnimatedContent(
                state,
                transitionSpec = { (fadeIn(tween(220)) togetherWith fadeOut(tween(90))) using SizeTransform { _, _ -> Motion.gentle() } },
                label = "link",
                // Animate between kinds of content only: progress updates while resolving just change the text.
                contentKey = { it::class },
            ) { shown ->
                when (shown) {
                    LinkState.Idle -> Box(Modifier.fillMaxWidth().height(1.dp))
                    is LinkState.Resolving -> Resolving(shown.text)
                    is LinkState.Failed -> ErrorState(
                        shown.message,
                        if (shown.canRetry) ({ app.openLink(shown.text) }) else null,
                        title = "Couldn't open that link",
                    )
                    is LinkState.Found -> when (val item = shown.item) {
                        is SearchItem.Video -> FoundVideo(item.video, shown.note, close)
                        is SearchItem.Channel -> FoundChannel(item.channel, close)
                    }
                    is LinkState.FoundCollection -> FoundCollection(shown.name, shown.items, shown.note, close)
                }
            }
        }
    }
}

@Composable
private fun Resolving(link: String) {
    val phase = rememberShimmerPhase()
    Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SkeletonBlock(phase, Modifier.fillMaxWidth().aspectRatio(16f / 9f), Radius.l)
        SkeletonBlock(phase, Modifier.fillMaxWidth(0.8f).height(18.dp))
        SkeletonBlock(phase, Modifier.fillMaxWidth(0.45f).height(12.dp))
        Text(link, style = Slate.type.monoSmall, color = Slate.colors.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun FoundVideo(video: VideoItem, note: String?, close: (() -> Unit) -> Unit) {
    val app = LocalApp.current
    val nav = LocalNav.current
    val inLibrary = rememberInLibrary(video.id)
    Column(Modifier.padding(horizontal = 20.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
            Artwork(video.thumbnailUrl, Modifier.fillMaxSize(), RoundedCornerShape(Radius.l), trimLetterbox = false)
            DurationBadge(if (video.isLive) "LIVE" else formatDuration(video.durationSec), Modifier.align(Alignment.BottomEnd).padding(8.dp))
        }
        Spacer(Modifier.height(14.dp))
        Text(video.title, style = Slate.type.headline, maxLines = 3, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(4.dp))
        Text(video.channelName, style = Slate.type.body, color = Slate.colors.textSecondary)
        val meta = listOfNotNull(videoMeta(video).takeIf { it.isNotEmpty() }, note).joinToString("  \u00b7  ")
        if (meta.isNotEmpty()) Overline(meta, Modifier.padding(top = 4.dp))
        Spacer(Modifier.height(18.dp))
        PillButton(
            if (inLibrary) "In your library" else "Add to library",
            { app.add(video) },
            Modifier.fillMaxWidth(),
            if (inLibrary) PillStyle.Secondary else PillStyle.Primary,
            if (inLibrary) Icons.Rounded.Check else Icons.Rounded.Add,
            enabled = !inLibrary,
        )
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton("Play now", { close { app.playNow(video) } }, Modifier.weight(1f), PillStyle.Secondary, Icons.Rounded.PlayArrow)
            val channelId = video.channelId
            if (channelId != null) {
                PillButton("Channel", { close { nav.openChannel(channelId) } }, Modifier.weight(1f), PillStyle.Secondary)
            }
        }
    }
}

@Composable
private fun FoundCollection(name: String?, items: List<VideoItem>, note: String?, close: (() -> Unit) -> Unit) {
    val app = LocalApp.current
    val nav = LocalNav.current
    val tracks = remember(items) { items.map { it.asStreamTrack() } }
    Column(Modifier.padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        PlaylistArt(tracks, Modifier.size(120.dp), Radius.l)
        Spacer(Modifier.height(14.dp))
        Text(name ?: "Shared playlist", style = Slate.type.headline, textAlign = TextAlign.Center)
        val length = items.sumOf { it.durationSec.coerceAtLeast(0) }
        Overline(plural(items.size, "track") + if (length > 0) "  ·  ${formatTotal(length)}" else "", Modifier.padding(top = 6.dp))
        if (note != null) {
            Text(note, Modifier.padding(top = 4.dp), style = Slate.type.monoSmall, color = Slate.colors.textTertiary, textAlign = TextAlign.Center)
        }
        Spacer(Modifier.height(18.dp))
        PillButton(
            "Save as playlist",
            { close { app.saveCollection(name, items) { id -> nav.openPlaylist(id) } } },
            Modifier.fillMaxWidth(),
            PillStyle.Primary,
            Icons.Rounded.Add,
        )
        PillButton("Play now", { close { app.playAll(tracks) } }, Modifier.fillMaxWidth().padding(top = 8.dp), PillStyle.Secondary, Icons.Rounded.PlayArrow)
    }
}

@Composable
private fun FoundChannel(channel: ChannelItem, close: (() -> Unit) -> Unit) {
    val app = LocalApp.current
    val nav = LocalNav.current
    val library = LocalDeps.current.library
    val channels by remember { library.channels() }.collectAsStateWithLifecycle(emptyList())
    val saved = channels.any { it.id == channel.id }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Avatar(channel.avatarUrl, Modifier.size(96.dp).border(Dp.Hairline, Slate.colors.hairlineStrong, CircleShape))
        Spacer(Modifier.height(14.dp))
        Text(channel.name, style = Slate.type.headline, textAlign = TextAlign.Center)
        if (channel.subscriberCount >= 0) Overline("${formatCount(channel.subscriberCount)} subscribers", Modifier.padding(top = 6.dp))
        Spacer(Modifier.height(18.dp))
        PillButton("Open channel", { close { nav.openChannel(channel.id) } }, Modifier.fillMaxWidth())
        PillButton(
            if (saved) "Saved" else "Save channel",
            { app.saveChannel(channel) },
            Modifier.fillMaxWidth().padding(top = 8.dp),
            PillStyle.Secondary,
            if (saved) Icons.Rounded.Check else Icons.Rounded.Add,
            enabled = !saved,
        )
    }
}
