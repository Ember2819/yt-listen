package dev.ytlisten.ui.channel

import androidx.compose.material.icons.rounded.Person
import dev.ytlisten.ui.components.SpinningOutline
import dev.ytlisten.ui.shapes.Shapes
import dev.ytlisten.ui.shapes.PolygonShape
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import dev.ytlisten.ui.components.Dock
import dev.ytlisten.ui.components.DockedBar
import dev.ytlisten.ui.components.CircleStyle
import dev.ytlisten.platform.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import dev.ytlisten.platform.LocalPlatformContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ytlisten.core.ChannelDetails
import dev.ytlisten.core.SavedChannel
import dev.ytlisten.core.VideoItem
import dev.ytlisten.core.XId
import dev.ytlisten.ui.common.LocalApp
import dev.ytlisten.ui.common.LocalBottomInset
import dev.ytlisten.ui.common.LocalNav
import dev.ytlisten.ui.common.OnNearEnd
import dev.ytlisten.ui.common.depsViewModel
import dev.ytlisten.ui.common.formatCount
import dev.ytlisten.ui.common.plural
import dev.ytlisten.ui.common.rememberHaptics
import dev.ytlisten.ui.common.shareLink
import dev.ytlisten.ui.components.Artwork
import dev.ytlisten.ui.components.PillStyle
import dev.ytlisten.ui.components.Chip
import dev.ytlisten.ui.components.ConfirmDialog
import dev.ytlisten.ui.components.EmptyState
import dev.ytlisten.ui.components.ErrorState
import dev.ytlisten.ui.components.Hairline
import dev.ytlisten.ui.components.InlineError
import dev.ytlisten.ui.components.SectionHeader
import dev.ytlisten.ui.components.SkeletonBlock
import dev.ytlisten.ui.components.SkeletonKind
import dev.ytlisten.ui.components.SkeletonRows
import dev.ytlisten.ui.components.PillButton
import dev.ytlisten.ui.components.CircleIconButton
import dev.ytlisten.ui.components.SlateToggle
import dev.ytlisten.ui.components.VideoActionsSheet
import dev.ytlisten.ui.components.VideoRow
import dev.ytlisten.ui.components.tappable
import dev.ytlisten.ui.dither.DitherEdge
import dev.ytlisten.ui.dither.Illustration
import dev.ytlisten.ui.dither.ditherRamp
import dev.ytlisten.ui.dither.rememberShimmerPhase
import dev.ytlisten.ui.theme.LocalDither
import dev.ytlisten.ui.theme.Motion
import dev.ytlisten.ui.theme.Slate

private val BannerHeight = 124.dp

@Composable
fun ChannelScreen(channelId: String) {
    val model = depsViewModel(key = "channel:$channelId") { deps, app -> ChannelViewModel(channelId, deps, app) }
    val savedChannels by model.savedChannels.collectAsStateWithLifecycle()
    val app = LocalApp.current
    val nav = LocalNav.current
    val context = LocalPlatformContext.current
    val haptics = rememberHaptics()
    val colors = Slate.colors
    val state = rememberLazyListState()
    val bottom = LocalBottomInset.current
    val status = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    var menu by remember { mutableStateOf<VideoItem?>(null) }
    var confirmAll by rememberSaveable { mutableStateOf(false) }
    val details = model.details
    val onX = XId.isAccount(channelId)
    val density = LocalDensity.current
    val threshold = with(density) { (BannerHeight + 40.dp).roundToPx() }
    val scrolled by remember(state) {
        derivedStateOf { state.firstVisibleItemIndex > 0 || state.firstVisibleItemScrollOffset > threshold }
    }

    BackHandler(model.selecting) { model.stopSelecting() }
    val nextPage = model.nextPage
    if (nextPage != null && !model.loading && !model.loadingMore && model.moreError == null && !model.pagingPaused) {
        if (model.shown.isEmpty()) {
            LaunchedEffect(nextPage) { model.loadMore() }
        } else {
            OnNearEnd(state, model.videos.size) { model.loadMore() }
        }
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            state,
            PaddingValues(bottom = bottom + if (model.selecting) 76.dp else 8.dp),
        ) {
            if (details == null) {
                item(key = "pending") {
                    if (model.error != null) {
                        ErrorState(model.error!!, model::load, Modifier.padding(top = status + 96.dp), if (onX) "Couldn't open @${XId.username(channelId)}" else "Couldn't open this channel")
                    } else {
                        ChannelSkeleton(status)
                    }
                }
            } else {
                item(key = "header") {
                    val channels = savedChannels
                    val saved = channels?.firstOrNull { it.id == details.channel.id }
                    ChannelHeader(
                        details = details,
                        saved = saved,
                        membershipLoaded = channels != null,
                        status = status,
                        onToggleSave = {
                            haptics.toggle(saved == null)
                            model.setSaved(shouldSave = saved == null)
                        },
                        onAutoAdd = {
                            haptics.toggle(it)
                            model.setAutoAdd(it)
                        },
                        onShare = { shareLink(context, details.channel.name, details.channel.url) },
                    )
                }
                item(key = "videosHeader") {
                    Row(Modifier.padding(top = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                        SectionHeader(
                            if (model.kind == UploadKind.LIVESTREAMS) "Livestreams" else "Videos",
                            Modifier.weight(1f),
                            count = if (model.shown.isEmpty()) null else "${model.shown.size}${if (model.nextPage != null) "+" else ""}",
                        )
                        if (model.addable.isNotEmpty()) {
                            CircleIconButton(
                                if (model.selecting) Icons.Rounded.Close else Icons.Rounded.Checklist,
                                if (model.selecting) "Stop selecting" else "Select videos",
                                { if (model.selecting) model.stopSelecting() else model.startSelecting() },
                                tint = colors.textSecondary,
                            )
                            PillButton("Add all", { confirmAll = true }, Modifier.padding(start = 4.dp, end = 14.dp), PillStyle.Secondary, Icons.Rounded.Add, compact = true)
                        }
                    }
                }
                item(key = "kinds") {
                    Column(Modifier.padding(horizontal = 20.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            model.kinds.forEach { kind -> Chip(kind.label, model.kind == kind, { model.selectKind(kind) }) }
                        }
                        if (onX && model.kind == UploadKind.LIVESTREAMS) {
                            Text(
                                "X sends replays with the picture, so an hour can use up to 500 MB of data. Listen keeps only the audio.",
                                Modifier.padding(top = 4.dp, bottom = 6.dp),
                                style = Slate.type.small,
                                color = colors.textSecondary,
                            )
                        }
                    }
                }
                items(model.shown, key = { it.id }) { video ->
                    VideoRow(
                        video,
                        onClick = {
                            if (model.selecting) {
                                haptics.tick()
                                model.toggle(video.id)
                            } else app.playNow(video.withChannel(details))
                        },
                        onLongClick = {
                            if (model.selecting) model.toggle(video.id) else menu = video.withChannel(details)
                        },
                        modifier = Modifier.animateItem(),
                        showChannel = false,
                        selectionMode = model.selecting,
                        selected = video.id in model.selection,
                    )
                }
                val moreError = model.moreError
                when {
                    model.loadingMore -> item(key = "more") { SkeletonRows(SkeletonKind.Video, 2) }
                    moreError != null -> item(key = "moreError") {
                        InlineError(moreError, { model.loadMore(retry = true) })
                    }
                    model.pagingPaused -> item(key = "continue") {
                        Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                            PillButton("Load more", { model.loadMore(retry = true) })
                        }
                    }
                    model.shown.isEmpty() && nextPage != null -> item(key = "more") { SkeletonRows(SkeletonKind.Video, 2) }
                    model.shown.isEmpty() -> item(key = "noVideos") {
                        when {
                            !onX && model.kind == UploadKind.LIVESTREAMS -> EmptyState(Illustration.Wave, "No livestreams", "This channel isn't live and has no past streams to play.")
                            !onX -> EmptyState(Illustration.Wave, "No videos", "This channel hasn't published anything we can play.")
                            model.kind == UploadKind.LIVESTREAMS -> EmptyState(Illustration.Wave, "No livestreams", "None of the posts X shows signed-out visitors has a livestream you can replay.")
                            else -> EmptyState(Illustration.Wave, "No videos", "None of the posts X shows signed-out visitors has a video.")
                        }
                    }
                }
            }
        }

        ChannelTopBar(details?.channel?.name.orEmpty(), scrolled, status, nav::back)

        if (model.selecting) {
            DisposableEffect(Unit) {
                val undock = app.dockBar()
                onDispose { undock() }
            }
        }
        AnimatedVisibility(
            model.selecting,
            Modifier.align(Alignment.BottomCenter).padding(bottom = (bottom - Dock.Clearance + Dock.Gap).coerceAtLeast(0.dp)),
            enter = slideInVertically(Motion.snappy()) { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
        ) {
            DockedBar {
                Text("${model.selection.size} selected", Modifier.weight(1f).padding(start = 12.dp), style = Slate.type.bodyStrong, maxLines = 1)
                PillButton(
                    if (model.selection.size == model.addable.size) "None" else "All",
                    model::toggleAll,
                    style = PillStyle.Ghost,
                )
                PillButton("Add ${model.selection.size}", model::addSelected, icon = Icons.Rounded.Add, enabled = model.selection.isNotEmpty())
            }
        }
    }

    menu?.let { VideoActionsSheet(it, onDismiss = { menu = null }, showChannelAction = false) }
    if (confirmAll && details != null) {
        ConfirmDialog(
            title = "Add ${plural(model.addable.size, if (model.kind == UploadKind.LIVESTREAMS) "livestream" else "video")}?",
            body = "Everything listed so far from ${details.channel.name} will be added and its audio downloaded." +
                if (model.nextPage != null) " Scroll further to include older uploads." else "",
            confirmLabel = "Add all",
            onConfirm = { app.addAll(model.addable.map { it.withChannel(details) }) },
            onDismiss = { confirmAll = false },
        )
    }
}

/** Channel listings often omit the channel on each entry; fill it back in before saving. */
private fun VideoItem.withChannel(details: ChannelDetails): VideoItem = copy(
    channelName = channelName.ifBlank { details.channel.name },
    channelId = channelId ?: details.channel.id,
)

@Composable
private fun ChannelTopBar(name: String, solid: Boolean, status: Dp, onBack: () -> Unit) {
    val colors = Slate.colors
    val alpha = animateFloatAsState(if (solid) 1f else 0f, label = "bar")
    Box(Modifier.fillMaxWidth().height(status + 60.dp)) {
        Column(Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha.value }.background(colors.bg)) {
            Spacer(Modifier.weight(1f))
            Hairline()
        }
        Row(Modifier.statusBarsPadding().height(60.dp).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            CircleIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back", onBack, style = CircleStyle.Tonal)
            Spacer(Modifier.width(10.dp))
            Text(
                name,
                Modifier.weight(1f).graphicsLayer { this.alpha = alpha.value },
                style = Slate.type.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Lays the node out [by] higher than it would sit and gives the space back, so what follows moves up with it. */
private fun Modifier.pullUp(by: Dp): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    val shift = by.roundToPx()
    layout(placeable.width, (placeable.height - shift).coerceAtLeast(0)) { placeable.place(0, -shift) }
}

@Composable
private fun ChannelHeader(
    details: ChannelDetails,
    saved: SavedChannel?,
    membershipLoaded: Boolean,
    status: Dp,
    onToggleSave: () -> Unit,
    onAutoAdd: (Boolean) -> Unit,
    onShare: () -> Unit,
) {
    val colors = Slate.colors
    val channel = details.channel
    val username = XId.username(channel.id)
    val intensity = LocalDither.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().height(status + BannerHeight)) {
            if (details.bannerUrl != null) {
                Artwork(details.bannerUrl, Modifier.fillMaxSize(), RoundedCornerShape(0.dp), trimLetterbox = false)
            } else {
                Box(Modifier.fillMaxSize().background(colors.surface))
            }
            // The lower part of the banner dissolves into the page: nothing at its top, solid at the bottom,
            // so the art has no bottom edge at all. Underneath, the art also fades toward the page over the last
            // stretch, so the ramp's final sparse cells land on near-page colour instead of reading as a dotted rule.
            // The fade alone stands in when dithering is off.
            val fade = Modifier.fillMaxWidth().fillMaxHeight(0.62f).align(Alignment.BottomCenter)
            val settle = Brush.verticalGradient(
                if (intensity > 0f) 0.45f to colors.bg.copy(alpha = 0f) else 0f to colors.bg.copy(alpha = 0f),
                1f to colors.bg,
            )
            Box(if (intensity > 0f) fade.background(settle).ditherRamp(DitherEdge.Bottom, colors.bg) else fade.background(settle))
        }
        Column(Modifier.padding(horizontal = 20.dp)) {
            // The avatar overlaps the banner's dissolve; the actions sit on its baseline to the right.
            Row(Modifier.fillMaxWidth().pullUp(44.dp), verticalAlignment = Alignment.Bottom) {
                Box(Modifier.offset(x = (-6).dp).size(96.dp), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(88.dp).background(colors.bg, PolygonShape(Shapes.Cookie12)))
                    SpinningOutline(Shapes.Cookie12, Modifier.fillMaxSize(), color = colors.accent.copy(alpha = 0.55f), periodMs = 36_000)
                    Artwork(
                        channel.avatarUrl,
                        Modifier.size(80.dp),
                        PolygonShape(Shapes.Cookie12),
                        contentDescription = "${channel.name} avatar",
                        fallback = Icons.Rounded.Person,
                        trimLetterbox = false,
                    )
                }
                Spacer(Modifier.weight(1f))
                Row(Modifier.padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (membershipLoaded) {
                        PillButton(
                            if (saved != null) "Saved" else if (username != null) "Save account" else "Save channel",
                            onToggleSave,
                            style = if (saved == null) PillStyle.Primary else PillStyle.Secondary,
                            icon = if (saved == null) Icons.Rounded.Add else Icons.Rounded.Check,
                            haptic = false,
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    CircleIconButton(Icons.Rounded.Share, if (username != null) "Share account" else "Share channel", onShare, style = CircleStyle.Tonal)
                }
            }
            Text(
                channel.name,
                Modifier.padding(top = 14.dp).semantics { heading() },
                style = Slate.type.display,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val stats = buildList {
                if (username != null) add("@$username on X")
                if (channel.subscriberCount >= 0) add("${formatCount(channel.subscriberCount)} ${if (username != null) "followers" else "subscribers"}")
                if (channel.videoCount >= 0) add("${formatCount(channel.videoCount)} videos")
            }.joinToString(" · ")
            if (stats.isNotEmpty()) {
                Text(stats, Modifier.padding(top = 4.dp), style = Slate.type.small, color = colors.textSecondary, maxLines = 1)
            }
            val description = channel.description?.trim()
            if (!description.isNullOrEmpty()) {
                Text(
                    description,
                    Modifier
                        .padding(top = 12.dp)
                        .animateContentSize(Motion.gentle())
                        .tappable({ expanded = !expanded }, scale = 1f, onClickLabel = if (expanded) "Show less" else "Show more"),
                    style = Slate.type.body,
                    color = colors.textSecondary,
                    maxLines = if (expanded) 40 else 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            AnimatedVisibility(saved != null, enter = expandVertically(Motion.gentle()) + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                val enabled = saved?.autoDownload == true
                val shape = RoundedCornerShape(Dock.CardRadius)
                Row(
                    Modifier
                        .padding(top = 16.dp)
                        .fillMaxWidth()
                        .heightIn(min = 64.dp)
                        .clip(shape)
                        .background(colors.surface)
                        .tappable({ onAutoAdd(!enabled) }, scale = 0.99f, role = Role.Switch)
                        .semantics { toggleableState = ToggleableState(enabled) }
                        .padding(start = 18.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Auto-add new uploads", style = Slate.type.bodyStrong)
                        Text(
                            if (username != null) "New videos over a minute and livestream replays are downloaded when you refresh." else "New videos are downloaded when you refresh.",
                            Modifier.padding(top = 2.dp),
                            style = Slate.type.small,
                            color = colors.textSecondary,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    SlateToggle(enabled, null)
                }
            }
        }
    }
}

@Composable
private fun ChannelSkeleton(status: Dp) {
    val phase = rememberShimmerPhase()
    Column {
        SkeletonBlock(phase, Modifier.fillMaxWidth().height(status + BannerHeight), 0.dp)
        Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            SkeletonBlock(phase, Modifier.size(80.dp), 40.dp)
            SkeletonBlock(phase, Modifier.fillMaxWidth(0.6f).height(28.dp))
            SkeletonBlock(phase, Modifier.fillMaxWidth(0.4f).height(11.dp))
            SkeletonBlock(phase, Modifier.fillMaxWidth().height(44.dp), 22.dp)
        }
        SkeletonRows(SkeletonKind.Video, 4)
    }
}
