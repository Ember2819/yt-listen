package dev.ytlisten.ui.player

import dev.ytlisten.platform.InputHints
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import dev.ytlisten.ui.common.LocalVolumeButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.graphics.shapes.Morph
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ytlisten.core.Chapter
import dev.ytlisten.core.Chapters
import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.PlayerState
import dev.ytlisten.core.RepeatMode
import dev.ytlisten.core.Track
import dev.ytlisten.core.behindLiveMs
import dev.ytlisten.core.isLiveStream
import dev.ytlisten.ui.common.LocalApp
import dev.ytlisten.ui.common.LocalDeps
import dev.ytlisten.ui.common.LocalNav
import dev.ytlisten.ui.common.asVideo
import dev.ytlisten.ui.common.formatMs
import dev.ytlisten.ui.common.formatSpeed
import dev.ytlisten.ui.common.plural
import dev.ytlisten.ui.common.rememberHaptics
import dev.ytlisten.ui.components.AddButton
import dev.ytlisten.ui.components.CircleButtonFrame
import dev.ytlisten.ui.components.CircleIconButton
import dev.ytlisten.ui.components.CircleSize
import dev.ytlisten.ui.components.CircleStyle
import dev.ytlisten.ui.components.LoadingIndicator
import dev.ytlisten.ui.components.MinTouch
import dev.ytlisten.ui.components.PlayPauseIcon
import dev.ytlisten.ui.components.SeekBar
import dev.ytlisten.ui.components.downloadStatusText
import dev.ytlisten.ui.components.pressScale
import dev.ytlisten.ui.components.rememberMorphShape
import dev.ytlisten.ui.components.tappable
import dev.ytlisten.ui.dither.DitherEdge
import dev.ytlisten.ui.dither.ditherRamp
import dev.ytlisten.ui.shapes.Shapes
import dev.ytlisten.ui.shapes.morphPath
import dev.ytlisten.ui.theme.LocalDither
import dev.ytlisten.ui.theme.LocalDitherAccents
import dev.ytlisten.ui.theme.LocalReduceMotion
import dev.ytlisten.ui.theme.Motion
import dev.ytlisten.ui.theme.Radius
import dev.ytlisten.ui.theme.Slate
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val SEEK_STEP_MS = 10_000L

/** The large artwork's corners, shared with the host that draws it. */
internal val ArtRadius = Radius.l

/** The narrowest margin beside the artwork, which the double-tap hints sit in. */
private val HintGutter = 24.dp

internal fun spectrumSpace(landscape: Boolean, compact: Boolean): Dp = when {
    landscape -> 44.dp
    compact -> 48.dp
    else -> 72.dp
}

@Composable
internal fun NowPlaying(
    state: PlayerState,
    track: Track,
    clock: PlaybackClock,
    chapters: List<Chapter>,
    swipe: ArtSwipe,
    onSlot: (Rect) -> Unit,
    onCollapse: () -> Unit,
    overlay: PlayerOverlay,
    onOverlay: (PlayerOverlay) -> Unit,
    modifier: Modifier = Modifier,
) {
    var root by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val report: (LayoutCoordinates) -> Unit = { slot ->
        val base = root
        if (base != null && base.isAttached && slot.isAttached) {
            val origin = base.localPositionOf(slot, Offset.Zero)
            onSlot(Rect(origin, Size(slot.size.width.toFloat(), slot.size.height.toFloat())))
        }
    }

    Box(modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxSize().onPlaced { root = it }) {
            val landscape = maxWidth > maxHeight
            val compact = maxHeight < 670.dp
            val actionsInHeader = landscape && maxHeight < 390.dp
            val space = spectrumSpace(landscape, compact)
            val controls: @Composable ColumnScope.() -> Unit = {
                TitleBlock(track, state.isLive, compact, onCollapse)
                Spacer(Modifier.height(if (compact) 2.dp else 12.dp))
                SeekSection(clock, state.isLive, chapters) { onOverlay(PlayerOverlay.Chapters) }
                Spacer(Modifier.height(if (compact) 0.dp else 6.dp))
                Transport(state, compact)
                if (!actionsInHeader) {
                    Spacer(Modifier.height(if (compact) 2.dp else 14.dp))
                    PlayerActions(state, overlay, compact, onOverlay)
                }
            }
            if (landscape) {
                Row(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                    ArtSlot(
                        state, track, clock, swipe, report,
                        Modifier.weight(1f).fillMaxHeight().padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = space),
                    )
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        if (actionsInHeader) {
                            TopBar(state, onCollapse, onOverlay) { PlayerActions(state, overlay, true, onOverlay, inHeader = true) }
                        } else {
                            TopBar(state, onCollapse, onOverlay)
                        }
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Column(Modifier.verticalScroll(rememberScrollState()), content = controls)
                        }
                    }
                }
            } else {
                Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                    TopBar(state, onCollapse, onOverlay)
                    ArtSlot(
                        state, track, clock, swipe, report,
                        Modifier.weight(1f).fillMaxWidth().padding(
                            start = 24.dp, end = 24.dp, top = if (compact) 6.dp else 12.dp,
                            bottom = space,
                        ),
                    )
                    controls()
                    Spacer(Modifier.height(if (compact) 4.dp else 10.dp))
                }
            }
        }
    }
}

@Composable
private fun TopBar(
    state: PlayerState,
    onCollapse: () -> Unit,
    onOverlay: (PlayerOverlay) -> Unit,
    actions: (@Composable () -> Unit)? = null,
) {
    Row(Modifier.fillMaxWidth().height(if (actions == null) 60.dp else 48.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        CircleIconButton(Icons.Rounded.KeyboardArrowDown, "Collapse player", onCollapse, style = CircleStyle.Ghost, iconSize = 28.dp)
        if (actions != null) {
            Box(Modifier.weight(1f)) { actions() }
        } else Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Now playing", style = Slate.type.button, color = Slate.colors.text)
            if (state.queue.size > 1 && state.currentIndex >= 0) {
                Text(
                    "${state.currentIndex + 1} / ${state.queue.size}",
                    Modifier.padding(top = 1.dp),
                    style = Slate.type.monoSmall,
                    color = Slate.colors.textTertiary,
                )
            }
        }
        LocalVolumeButton.current?.invoke()
        CircleIconButton(Icons.Rounded.MoreVert, "Track options", { onOverlay(PlayerOverlay.Menu) }, style = CircleStyle.Ghost)
    }
}

/** Reserves the artwork's place and owns its gestures; the picture itself is drawn by the host. */
@Composable
private fun ArtSlot(
    state: PlayerState,
    track: Track,
    clock: PlaybackClock,
    swipe: ArtSwipe,
    report: (LayoutCoordinates) -> Unit,
    modifier: Modifier = Modifier,
) {
    val player = LocalDeps.current.player
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    var flashSide by remember { mutableIntStateOf(0) }
    var flashCount by remember { mutableIntStateOf(0) }
    val flash = remember { Animatable(0f) }
    var width by remember { mutableIntStateOf(1) }
    val drag = rememberDraggableState { swipe.offset += it }
    val current by rememberUpdatedState(state)

    LaunchedEffect(flashCount) {
        if (flashCount == 0) return@LaunchedEffect
        flash.snapTo(1f)
        delay(380)
        flash.animateTo(0f, tween(240))
    }

    fun jump(direction: Int) {
        val target = (clock.positionMs + direction * SEEK_STEP_MS).coerceAtLeast(0)
        val bounded = if (clock.durationMs > 0) target.coerceAtMost(clock.durationMs) else target
        player.seekTo(bounded)
        clock.positionMs = bounded
        haptics.tick()
        flashSide = direction
        flashCount++
    }

    // Sits on the slot's floor, so the spectrum and the title keep the same distance from it whatever its size.
    BoxWithConstraints(modifier, contentAlignment = Alignment.BottomCenter) {
        val side = min(maxWidth, maxHeight)
        val shape = RoundedCornerShape(ArtRadius)
        Box(
            Modifier
                .size(side)
                .onGloballyPositioned {
                    width = it.size.width
                    report(it)
                }
                .clip(shape)
                .semantics {
                    contentDescription = "Artwork for ${track.title}. ${InputHints.artwork}"
                    customActions = listOf(
                        CustomAccessibilityAction("Next track") { player.next(); true },
                        CustomAccessibilityAction("Previous track") { player.previous(); true },
                        CustomAccessibilityAction("Forward 10 seconds") { jump(1); true },
                        CustomAccessibilityAction("Back 10 seconds") { jump(-1); true },
                    )
                }
                .pointerInput(Unit) {
                    detectTapGestures(onDoubleTap = { jump(if (it.x < size.width / 2) -1 else 1) })
                }
                .draggable(
                    drag,
                    Orientation.Horizontal,
                    onDragStopped = { velocity ->
                        val offset = swipe.offset
                        val direction = swipeDirection(offset, velocity, width * 0.26f, 1500f)
                        // Swiping left reveals what comes next.
                        if (direction != 0 && current.canSkip(forward = direction < 0)) {
                            haptics.confirm()
                            scope.launch {
                                swipe.fling(direction, width * 1.25f, velocity) { player.swipeSkip(forward = direction < 0) }
                            }
                        } else {
                            swipe.settle()
                        }
                    },
                ),
        ) {
            if (flashSide != 0) {
                Box(
                    Modifier
                        .align(if (flashSide < 0) Alignment.CenterStart else Alignment.CenterEnd)
                        .fillMaxHeight()
                        .fillMaxWidth(0.42f)
                        .graphicsLayer { alpha = flash.value }
                        .then(
                            // Darkest at the edge that was tapped, thinning out towards the middle.
                            if (LocalDither.current > 0f) {
                                Modifier.ditherRamp(if (flashSide < 0) DitherEdge.Left else DitherEdge.Right, Slate.colors.bg) { 0.85f }
                            } else {
                                val shade = Slate.colors.bg.copy(alpha = 0.7f)
                                val clear = Color.Transparent
                                Modifier.background(Brush.horizontalGradient(if (flashSide < 0) listOf(shade, clear) else listOf(clear, shade)))
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (flashSide < 0) "−10s" else "+10s",
                        Modifier.clip(RoundedCornerShape(Radius.s)).background(Slate.colors.bg).padding(horizontal = 10.dp, vertical = 6.dp),
                        style = Slate.type.mono,
                        color = Slate.colors.text,
                    )
                }
            }
        }
        // The artwork sits on the slot's floor, so centre the hints on it rather than on the slot.
        Box(Modifier.fillMaxWidth().height(side), contentAlignment = Alignment.Center) {
            SeekHint(-1, side, swipe) { jump(-1) }
            SeekHint(1, side, swipe) { jump(1) }
        }
    }
}

/**
 * Small words running up (back) or down (forward) the margin beside artwork [artSide] wide and centred in the parent.
 * Double tapping the words seeks too. They clear out of the way while the artwork is swiped.
 */
@Composable
private fun SeekHint(direction: Int, artSide: Dp, swipe: ArtSwipe, onDoubleTap: () -> Unit) {
    val jump by rememberUpdatedState(onDoubleTap)
    // The full sentence doesn't fit beside the small artwork of a short landscape window.
    val roomy = artSide >= 240.dp * LocalDensity.current.fontScale
    val words = when {
        roomy && direction < 0 -> "${InputHints.doubleTap} to go back 10 seconds"
        roomy -> "${InputHints.doubleTap} to go forward 10 seconds"
        direction < 0 -> "${InputHints.doubleTap} −10s"
        else -> "${InputHints.doubleTap} +10s"
    }
    Text(
        words,
        Modifier
            .absoluteOffset(x = (artSide + HintGutter) / 2 * direction)
            .graphicsLayer { alpha = 1f - (abs(swipe.offset) / HintGutter.toPx()).coerceIn(0f, 1f) }
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { jump() }) }
            // The artwork already describes the gesture and offers it as an accessibility action.
            .clearAndSetSemantics {}
            .heightIn(max = artSide)
            .sideways(if (direction < 0) -90f else 90f)
            .padding(vertical = 4.dp),
        style = Slate.type.monoSmall,
        color = Slate.colors.textSecondary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** Turns the content a quarter turn by [degrees] (90 or -90), taking up the space it covers once turned. */
private fun Modifier.sideways(degrees: Float): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(Constraints(maxWidth = constraints.maxHeight))
    layout(placeable.height, placeable.width) {
        placeable.placeWithLayer(
            x = (placeable.height - placeable.width) / 2,
            y = (placeable.width - placeable.height) / 2,
        ) { rotationZ = degrees }
    }
}

/** Centres a control on the first line of the text beside it, without making the row any taller. */
private fun Modifier.centredOnLine(line: Dp) = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minHeight = 0))
    val height = line.roundToPx().coerceIn(constraints.minHeight, constraints.maxHeight)
    layout(placeable.width, height) { placeable.place(0, (height - placeable.height) / 2) }
}

@Composable
private fun TitleBlock(track: Track, onAir: Boolean, compact: Boolean, onCollapse: () -> Unit) {
    val library = LocalDeps.current.library
    val app = LocalApp.current
    val nav = LocalNav.current
    val haptics = rememberHaptics()
    val colors = Slate.colors
    val hidden by app.hidden.collectAsStateWithLifecycle()
    val live by remember(track.id) { library.track(track.id) }.collectAsStateWithLifecycle(null)
    val saved = live?.id == track.id && track.id !in hidden
    val shown = live?.takeIf { it.id == track.id } ?: track
    val titleStyle = Slate.type.headline
    val line = with(LocalDensity.current) { titleStyle.lineHeight.toDp() }

    Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp)) {
        if (shown.localPath == null) {
            Text(
                when {
                    onAir -> "Live"
                    saved && shown.downloadState != DownloadState.STREAMING -> "Streaming · ${downloadStatusText(shown)}"
                    else -> "Streaming"
                },
                Modifier.padding(bottom = 2.dp),
                style = Slate.type.small,
                color = colors.accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(verticalAlignment = Alignment.Top) {
            Text(
                shown.title,
                Modifier.weight(1f),
                style = titleStyle,
                maxLines = if (compact) 1 else 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(8.dp))
            Box(Modifier.centredOnLine(line), contentAlignment = Alignment.Center) {
                if (saved) {
                    FavouriteToggle(shown.favorite) {
                        haptics.toggle(!shown.favorite)
                        app.perform { library.setFavorite(shown.id, !shown.favorite) }
                    }
                } else if (!onAir && !shown.isLiveStream) {
                    AddButton(false, { app.add(shown.asVideo()) }, Modifier.padding(2.dp))
                }
            }
        }
        val channelId = shown.channelId
        Text(
            shown.channelName,
            Modifier
                .padding(end = 48.dp)
                .clip(RoundedCornerShape(Radius.xs))
                .tappable(
                    {
                        if (channelId != null) {
                            onCollapse()
                            nav.openChannel(channelId)
                        }
                    },
                    enabled = channelId != null,
                    onClickLabel = "Open channel",
                )
                .padding(vertical = 3.dp),
            style = Slate.type.body,
            color = colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * The favourite heart. Off, it is just the outline glyph; on, a soft cookie blooms out of a circle behind it and
 * turns a little as it settles, so the state reads from across the room without a box around it.
 */
@Composable
private fun FavouriteToggle(favourite: Boolean, onToggle: () -> Unit) {
    val colors = Slate.colors
    val still = LocalReduceMotion.current
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val bloom = animateFloatAsState(if (favourite) 1f else 0f, if (still) snap() else Motion.springy(), label = "favBloom")
    val press = animateFloatAsState(if (pressed && !still) 0.86f else 1f, if (pressed) Motion.press() else Motion.bouncy(), label = "favPress")
    val pop = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    val tint by animateColorAsState(if (favourite) colors.accent else colors.textSecondary, label = "favTint")
    val morph = remember { Morph(Shapes.Circle, Shapes.Cookie9) }
    val path = remember { Path() }
    Box(
        Modifier
            .size(MinTouch)
            .clickable(source, indication = null, role = Role.Button) {
                onToggle()
                if (!still && !favourite) scope.launch {
                    pop.snapTo(0.72f)
                    pop.animateTo(1f, Motion.bouncy())
                }
            }
            .semantics {
                contentDescription = if (favourite) "Remove from favourites" else "Add to favourites"
                stateDescription = if (favourite) "On" else "Off"
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(44.dp)
                .graphicsLayer {
                    val s = press.value * pop.value
                    scaleX = s
                    scaleY = s
                }
                .drawBehind {
                    val t = bloom.value.coerceIn(0f, 1f)
                    if (t > 0.01f) {
                        morphPath(morph, t, size, degrees = bloom.value * 36f, into = path)
                        drawPath(path, colors.accent, alpha = t * 0.2f)
                    }
                }
                .clip(CircleShape)
                .indication(source, LocalIndication.current),
            contentAlignment = Alignment.Center,
        ) {
            Icon(if (favourite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, null, Modifier.size(24.dp), tint = tint)
        }
    }
}

@Composable
private fun SeekSection(clock: PlaybackClock, live: Boolean, chapters: List<Chapter>, onChapters: () -> Unit) {
    val player = LocalDeps.current.player
    val haptics = rememberHaptics()
    var scrub by remember { mutableStateOf<Float?>(null) }
    val duration by remember(clock) { derivedStateOf { clock.durationMs } }
    val marks = remember(chapters, duration) {
        if (duration > 0) chapters.map { it.startMs.toFloat() / duration } else emptyList()
    }
    fun chapterAt(fraction: Float) = Chapters.indexAt(chapters, (fraction * clock.durationMs).toLong())
    // The times tuck up under the track rather than sitting a full touch target below it.
    Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp)) {
        SeekBar(
            fraction = { clock.fraction },
            buffered = { clock.bufferedFraction },
            onSeek = {
                val target = (it * clock.durationMs).toLong()
                player.seekTo(target)
                clock.positionMs = target
            },
            onScrub = {
                val before = scrub
                if (it != null && before != null && chapterAt(it) != chapterAt(before)) haptics.tick()
                scrub = it
            },
            description = "Playback position",
            enabled = duration > 0,
            dither = LocalDitherAccents.current,
            marks = marks,
        )
        if (live) {
            LiveTimes(clock, { scrub }) {
                haptics.tick()
                player.seekToLive()
            }
            return@Box
        }
        val elapsed by remember(clock) {
            derivedStateOf { formatMs(scrub?.let { (it * clock.durationMs).toLong() } ?: clock.positionMs) }
        }
        val remaining by remember(clock) {
            derivedStateOf {
                if (clock.durationMs <= 0) "–:––"
                else "−" + formatMs(clock.durationMs - (scrub?.let { (it * clock.durationMs).toLong() } ?: clock.positionMs))
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 32.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(elapsed, style = Slate.type.mono, color = if (scrub != null) Slate.colors.accent else Slate.colors.textSecondary)
            Box(Modifier.weight(1f).padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
                if (chapters.isNotEmpty()) {
                    // Follows the finger during a scrub, so a chapter can be found by dragging.
                    val index by remember(clock, chapters) {
                        derivedStateOf { scrub?.let(::chapterAt) ?: Chapters.indexAt(chapters, clock.positionMs) }
                    }
                    ChapterButton(chapters.getOrNull(index)?.title, scrub != null, onChapters)
                }
            }
            Text(remaining, style = Slate.type.mono, color = Slate.colors.textTertiary)
        }
    }
}

/** How far behind a livestream playback is, with the way back. A livestream has no beginning or end to count from. */
@Composable
private fun LiveTimes(clock: PlaybackClock, scrub: () -> Float?, onLive: () -> Unit) {
    val colors = Slate.colors
    val behind by remember(clock) {
        derivedStateOf {
            val position = scrub()?.let { (it * clock.durationMs).toLong() } ?: clock.positionMs
            // Whole seconds, so the label only changes when it reads differently.
            behindLiveMs(position, clock.durationMs) / 1000 * 1000
        }
    }
    Row(Modifier.fillMaxWidth().padding(start = 10.dp, end = 2.dp, top = 28.dp).height(28.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (behind > 0) "−${formatMs(behind)}" else "Live",
            Modifier.weight(1f),
            style = Slate.type.mono,
            color = if (scrub() != null || behind == 0L) colors.accent else colors.textSecondary,
        )
        if (behind > 0) {
            Text(
                "Go to live",
                Modifier
                    .clip(RoundedCornerShape(Radius.s))
                    .tappable(onLive, role = Role.Button)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                style = Slate.type.small,
                color = colors.accent,
            )
        }
    }
}

/** The chapter playing now, between the two times. Opens the list of them all. */
@Composable
private fun ChapterButton(title: String?, scrubbing: Boolean, onClick: () -> Unit) {
    val colors = Slate.colors
    Row(
        Modifier
            .clip(RoundedCornerShape(Radius.s))
            .tappable(onClick, onClickLabel = "Show chapters", role = Role.Button)
            .semantics(mergeDescendants = true) { contentDescription = if (title != null) "Chapter: $title" else "Chapters" }
            .padding(start = 8.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title ?: "Chapters",
            Modifier.weight(1f, fill = false).clearAndSetSemantics { },
            style = Slate.type.small,
            color = if (scrubbing) colors.accent else colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Icon(Icons.Rounded.ChevronRight, null, Modifier.size(16.dp), tint = colors.textTertiary)
    }
}

private val ModeSlot = MinTouch
private fun playSize(compact: Boolean) = if (compact) 64.dp else 80.dp

/**
 * The transport's five columns. The actions row beneath uses the same columns, so its outer pair sits under
 * shuffle and repeat, the inner pair under the skips, and the play button has the space below it to itself.
 */
@Composable
private fun TransportGrid(compact: Boolean, slot: @Composable (Int) -> Unit) {
    val skip = CircleSize.L.diameter
    val widths = listOf(ModeSlot, skip, playSize(compact), skip, ModeSlot)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        widths.forEachIndexed { index, width ->
            Box(Modifier.width(width), contentAlignment = Alignment.Center) { slot(index) }
        }
    }
}

@Composable
private fun Transport(state: PlayerState, compact: Boolean) {
    val player = LocalDeps.current.player
    val haptics = rememberHaptics()
    TransportGrid(compact) { slot ->
        when (slot) {
            0 -> ModeToggle(Icons.Rounded.Shuffle, "Shuffle", if (state.shuffle) "On" else "Off", state.shuffle) {
                haptics.toggle(!state.shuffle)
                player.setShuffle(!state.shuffle)
            }
            1 -> SkipButton(Icons.Rounded.SkipPrevious, "Previous", -1, player::previous)
            2 -> PlayButton(state.isPlaying || state.isBuffering, state.isBuffering, playSize(compact)) {
                haptics.confirm()
                player.playPause()
            }
            3 -> SkipButton(Icons.Rounded.SkipNext, "Next", 1, player::next)
            else -> ModeToggle(
                if (state.repeat == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                "Repeat",
                when (state.repeat) {
                    RepeatMode.OFF -> "Off"
                    RepeatMode.ALL -> "All"
                    RepeatMode.ONE -> "One"
                },
                state.repeat != RepeatMode.OFF,
            ) {
                haptics.tick()
                player.setRepeat(RepeatMode.entries[(state.repeat.ordinal + 1) % RepeatMode.entries.size])
            }
        }
    }
}

/** Previous or next: the glyph darts the way it skips and springs back. */
@Composable
private fun SkipButton(icon: ImageVector, description: String, direction: Int, onClick: () -> Unit) {
    val nudge = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val still = LocalReduceMotion.current
    CircleButtonFrame(
        description,
        {
            onClick()
            if (!still) scope.launch {
                nudge.snapTo(0f)
                nudge.animateTo(1f, tween(90))
                nudge.animateTo(0f, Motion.springy())
            }
        },
        CircleSize.L.diameter,
        style = CircleStyle.Ghost,
    ) { tint ->
        Icon(
            icon,
            null,
            Modifier.size(CircleSize.L.icon).graphicsLayer { translationX = nudge.value * direction * 7.dp.toPx() },
            tint = tint,
        )
    }
}

/**
 * The squircle every secondary player control shares: just a glyph at rest, an accent glyph on an accent-wash
 * squircle while switched on, and squeezed under the finger.
 */
@Composable
private fun WashedGlyph(
    icon: ImageVector,
    active: Boolean,
    source: MutableInteractionSource,
    size: Dp = 44.dp,
    glyph: Dp = 22.dp,
) {
    val colors = Slate.colors
    val fill by animateColorAsState(if (active) colors.accentWash else colors.accentWash.copy(alpha = 0f), label = "washFill")
    val tint by animateColorAsState(if (active) colors.accent else colors.textSecondary, label = "washTint")
    val shape = rememberMorphShape(source, pressedPercent = 26f, selected = active, selectedPercent = 34f)
    Box(
        Modifier
            .size(size)
            .pressScale(source, 0.9f)
            .clip(shape)
            .background(fill)
            .indication(source, LocalIndication.current),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size(glyph), tint = tint)
    }
}

@Composable
private fun ModeToggle(icon: ImageVector, label: String, value: String, active: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Box(
        Modifier
            .size(ModeSlot)
            .clickable(source, indication = null, role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = label
                stateDescription = value
            },
        contentAlignment = Alignment.Center,
    ) {
        WashedGlyph(icon, active, source)
    }
}

/**
 * The one filled control. Round while paused and a soft square while playing, so the shape itself says which
 * state it's in; pressing squeezes it tighter and it springs back. While audio loads, the glyph gives way to the
 * shape-shifting loader.
 */
@Composable
internal fun PlayButton(going: Boolean, buffering: Boolean, size: Dp, onClick: () -> Unit) {
    val colors = Slate.colors
    val still = LocalReduceMotion.current
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val target = when {
        pressed && !still -> 22f
        going -> 30f
        else -> 50f
    }
    val corner = animateFloatAsState(
        target,
        when {
            still -> snap()
            pressed -> Motion.press()
            else -> Motion.springy()
        },
        label = "playShape",
    )
    val squeeze = animateFloatAsState(if (pressed && !still) 0.92f else 1f, if (pressed) Motion.press() else Motion.bouncy(), label = "playPress")
    val shape = RoundedCornerShape(size * (corner.value.coerceIn(0f, 50f) / 100f))
    Box(
        Modifier
            .size(max(size, MinTouch))
            .clickable(source, indication = null, role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = if (going) "Pause" else "Play"
                if (buffering) stateDescription = "Loading"
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(size)
                .graphicsLayer {
                    scaleX = squeeze.value
                    scaleY = squeeze.value
                }
                .clip(shape)
                .background(colors.accent)
                .indication(source, LocalIndication.current),
            contentAlignment = Alignment.Center,
        ) {
            if (buffering && !still) {
                LoadingIndicator(size = size * 0.42f, color = colors.onAccent, description = null)
            } else {
                PlayPauseIcon(going, colors.onAccent, size = size * 0.47f)
            }
        }
    }
}

/** Ticks once a second while a sleep timer runs. */
@Composable
internal fun rememberRemaining(endsAt: Long?): String? {
    val text by produceState<String?>(null, endsAt) {
        if (endsAt == null) {
            value = null
            return@produceState
        }
        while (true) {
            val left = (endsAt - System.currentTimeMillis()).coerceAtLeast(0)
            value = formatMs(left + 999)
            delay(((left % 1000) + 20).coerceAtMost(1000))
        }
    }
    return if (endsAt == null) null else text
}

@Composable
private fun PlayerActions(
    state: PlayerState,
    overlay: PlayerOverlay,
    compact: Boolean,
    onOverlay: (PlayerOverlay) -> Unit,
    inHeader: Boolean = false,
) {
    val remaining = rememberRemaining(state.sleepTimerEndsAt)
    val sleep = when {
        remaining != null -> remaining
        state.sleepAtEndOfTrack -> "End of track"
        else -> null
    }
    val speed = formatSpeed(state.speed)
    val fast = state.speed != 1f
    val labels = !compact && !inHeader
    val actions: List<@Composable () -> Unit> = listOf(
        {
            Action(
                Icons.Rounded.Speed, "Playback speed", if (fast) speed else "Speed",
                active = fast || overlay == PlayerOverlay.Speed, stateText = speed, mono = fast, labelled = labels,
            ) { onOverlay(PlayerOverlay.Speed) }
        },
        {
            Action(
                Icons.Rounded.Bedtime, "Sleep timer", sleep ?: "Sleep",
                active = sleep != null || overlay == PlayerOverlay.Sleep, stateText = sleep ?: "Off",
                mono = remaining != null, labelled = labels,
            ) { onOverlay(PlayerOverlay.Sleep) }
        },
        {
            Action(
                Icons.Rounded.Lyrics, "Lyrics", "Lyrics",
                active = overlay == PlayerOverlay.Lyrics, stateText = null, labelled = labels,
            ) { onOverlay(PlayerOverlay.Lyrics) }
        },
        {
            Action(
                Icons.AutoMirrored.Rounded.QueueMusic, "Queue", "Queue",
                active = overlay == PlayerOverlay.Queue, stateText = plural(state.queue.size, "track"), labelled = labels,
            ) { onOverlay(PlayerOverlay.Queue) }
        },
    )
    if (inHeader) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            actions.forEach { it() }
        }
    } else {
        TransportGrid(compact) { slot ->
            when (slot) {
                0 -> actions[0]()
                1 -> actions[1]()
                3 -> actions[2]()
                4 -> actions[3]()
            }
        }
    }
}

private val ActionLabel = TextStyle(fontSize = 12.sp, lineHeight = 16.sp)

/** A secondary control: its glyph, with its name or current value set small beneath. */
@Composable
private fun Action(
    icon: ImageVector,
    description: String,
    caption: String,
    active: Boolean,
    stateText: String?,
    labelled: Boolean,
    mono: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = Slate.colors
    val haptics = rememberHaptics()
    val source = remember { MutableInteractionSource() }
    val captionColor by animateColorAsState(if (active) colors.accent else colors.textTertiary, label = "actionCaption")
    Column(
        Modifier
            .then(if (labelled) Modifier.requiredWidth(72.dp) else Modifier.size(MinTouch))
            .clickable(source, indication = null, role = Role.Button) {
                haptics.tick()
                onClick()
            }
            .semantics {
                contentDescription = description
                if (stateText != null) stateDescription = stateText
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        WashedGlyph(icon, active, source, size = 40.dp, glyph = 21.dp)
        if (labelled) {
            Text(
                caption,
                Modifier.padding(top = 2.dp).clearAndSetSemantics { },
                style = (if (mono) Slate.type.mono else Slate.type.small).merge(ActionLabel),
                color = captionColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
