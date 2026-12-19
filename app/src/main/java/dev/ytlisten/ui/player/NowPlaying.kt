package dev.ytlisten.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.PlayerState
import dev.ytlisten.core.RepeatMode
import dev.ytlisten.core.Track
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
import dev.ytlisten.ui.components.CircleToggle
import dev.ytlisten.ui.components.Overline
import dev.ytlisten.ui.components.PlayPauseIcon
import dev.ytlisten.ui.components.SeekBar
import dev.ytlisten.ui.components.downloadStatusText
import dev.ytlisten.ui.components.tappable
import dev.ytlisten.ui.dither.DitherEdge
import dev.ytlisten.ui.dither.ditherRamp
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
                TitleBlock(track, compact, onCollapse)
                Spacer(Modifier.height(if (compact) 4.dp else 14.dp))
                SeekSection(clock)
                Spacer(Modifier.height(if (compact) 2.dp else 10.dp))
                Transport(state, compact)
                if (!actionsInHeader) {
                    Spacer(Modifier.height(if (compact) 4.dp else 16.dp))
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
                            TopBar(state, onCollapse, onOverlay) { PlayerActions(state, overlay, true, onOverlay) }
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
                            start = 32.dp, end = 32.dp, top = if (compact) 6.dp else 16.dp,
                            bottom = space,
                        ),
                    )
                    controls()
                    Spacer(Modifier.height(8.dp))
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
                Text("${state.currentIndex + 1} / ${state.queue.size}", style = Slate.type.mono, color = Slate.colors.textSecondary)
            }
        }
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

    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val side = min(maxWidth, maxHeight)
        val shape = RoundedCornerShape(Radius.m)
        Box(
            Modifier
                .size(side)
                .onGloballyPositioned {
                    width = it.size.width
                    report(it)
                }
                .clip(shape)
                .semantics {
                    contentDescription = "Artwork for ${track.title}. Swipe to change track, double tap a side to seek."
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
        SeekHint(-1, side, swipe) { jump(-1) }
        SeekHint(1, side, swipe) { jump(1) }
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
        roomy && direction < 0 -> "Double tap to go back 10 seconds"
        roomy -> "Double tap to go forward 10 seconds"
        direction < 0 -> "Double tap −10s"
        else -> "Double tap +10s"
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

@Composable
private fun TitleBlock(track: Track, compact: Boolean, onCollapse: () -> Unit) {
    val library = LocalDeps.current.library
    val app = LocalApp.current
    val nav = LocalNav.current
    val haptics = rememberHaptics()
    val colors = Slate.colors
    val hidden by app.hidden.collectAsStateWithLifecycle()
    val live by remember(track.id) { library.track(track.id) }.collectAsStateWithLifecycle(null)
    val saved = live?.id == track.id && track.id !in hidden
    val shown = live?.takeIf { it.id == track.id } ?: track
    val still = LocalReduceMotion.current

    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            if (shown.localPath == null) {
                Overline(if (saved && shown.downloadState != DownloadState.STREAMING) "Streaming · ${downloadStatusText(shown)}" else "Streaming", color = colors.accent)
                Spacer(Modifier.height(4.dp))
            }
            Text(
                shown.title,
                style = Slate.type.headline,
                maxLines = if (compact) 1 else 2,
                overflow = TextOverflow.Ellipsis,
            )
            val channelId = shown.channelId
            Text(
                shown.channelName,
                Modifier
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
                    .padding(vertical = 4.dp),
                style = Slate.type.body,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(10.dp))
        if (saved) {
            val pop = remember { Animatable(1f) }
            val scope = rememberCoroutineScope()
            CircleToggle(
                shown.favorite,
                if (shown.favorite) "Remove from favourites" else "Add to favourites",
                {
                    haptics.toggle(!shown.favorite)
                    app.perform { library.setFavorite(shown.id, !shown.favorite) }
                    if (!still) scope.launch {
                        pop.snapTo(0.7f)
                        pop.animateTo(1f, Motion.bouncy())
                    }
                },
                Modifier.graphicsLayer {
                    scaleX = pop.value
                    scaleY = pop.value
                },
                diameter = 48.dp,
                haptic = false,
            ) { tint ->
                Icon(
                    if (shown.favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    null,
                    Modifier.size(23.dp),
                    tint = tint,
                )
            }
        } else {
            AddButton(false, { app.add(shown.asVideo()) })
        }
    }
}

@Composable
private fun SeekSection(clock: PlaybackClock) {
    val player = LocalDeps.current.player
    var scrub by remember { mutableStateOf<Float?>(null) }
    val duration by remember(clock) { derivedStateOf { clock.durationMs } }
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp)) {
        SeekBar(
            fraction = { clock.fraction },
            buffered = { clock.bufferedFraction },
            onSeek = {
                val target = (it * clock.durationMs).toLong()
                player.seekTo(target)
                clock.positionMs = target
            },
            onScrub = { scrub = it },
            description = "Playback position",
            enabled = duration > 0,
            dither = LocalDitherAccents.current,
        )
        val elapsed by remember(clock) {
            derivedStateOf { formatMs(scrub?.let { (it * clock.durationMs).toLong() } ?: clock.positionMs) }
        }
        val remaining by remember(clock) {
            derivedStateOf {
                if (clock.durationMs <= 0) "–:––"
                else "−" + formatMs(clock.durationMs - (scrub?.let { (it * clock.durationMs).toLong() } ?: clock.positionMs))
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp)) {
            Text(elapsed, style = Slate.type.mono, color = if (scrub != null) Slate.colors.accent else Slate.colors.textSecondary)
            Spacer(Modifier.weight(1f))
            Text(remaining, style = Slate.type.mono, color = Slate.colors.textSecondary)
        }
    }
}

@Composable
private fun Transport(state: PlayerState, compact: Boolean) {
    val player = LocalDeps.current.player
    val haptics = rememberHaptics()
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ModeToggle(Icons.Rounded.Shuffle, "Shuffle", if (state.shuffle) "On" else "Off", state.shuffle) {
            haptics.toggle(!state.shuffle)
            player.setShuffle(!state.shuffle)
        }
        SkipButton(Icons.Rounded.SkipPrevious, "Previous", -1, player::previous)
        PlayButton(state, if (compact) 64.dp else 78.dp) {
            haptics.confirm()
            player.playPause()
        }
        SkipButton(Icons.Rounded.SkipNext, "Next", 1, player::next)
        ModeToggle(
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

@Composable
private fun ModeToggle(icon: ImageVector, label: String, value: String, active: Boolean, onClick: () -> Unit) {
    CircleButtonFrame(label, onClick, 44.dp, stateText = value, haptic = false) {
        Icon(icon, null, Modifier.size(23.dp), tint = if (active) Slate.colors.accent else Slate.colors.textSecondary)
        if (active) Box(Modifier.padding(top = 34.dp).size(4.dp).background(Slate.colors.accent, CircleShape))
    }
}

@Composable
private fun PlayButton(state: PlayerState, size: Dp, onClick: () -> Unit) {
    val colors = Slate.colors
    val going = state.isPlaying || state.isBuffering
    Box(Modifier.size(size + 12.dp), contentAlignment = Alignment.Center) {
        if (state.isBuffering && !LocalReduceMotion.current) {
            CircularProgressIndicator(Modifier.fillMaxSize(), color = colors.accent, strokeWidth = 2.dp)
        }
        CircleButtonFrame(if (going) "Pause" else "Play", onClick, size, style = CircleStyle.Filled, haptic = false) { tint ->
            PlayPauseIcon(going, tint, size = 38.dp)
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
private fun PlayerActions(state: PlayerState, overlay: PlayerOverlay, compact: Boolean, onOverlay: (PlayerOverlay) -> Unit) {
    val remaining = rememberRemaining(state.sleepTimerEndsAt)
    val sleep = when {
        remaining != null -> remaining
        state.sleepAtEndOfTrack -> "End of track"
        else -> null
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = if (compact) 0.dp else 24.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.Top,
    ) {
        val speed = formatSpeed(state.speed)
        Action(
            "Playback speed",
            "Speed",
            active = state.speed != 1f || overlay == PlayerOverlay.Speed,
            stateText = speed,
            compact = compact,
            onClick = { onOverlay(PlayerOverlay.Speed) },
        ) { tint -> Text(speed, style = Slate.type.mono, color = tint, maxLines = 1) }
        Action(
            "Sleep timer",
            sleep ?: "Sleep",
            active = sleep != null || overlay == PlayerOverlay.Sleep,
            stateText = sleep ?: "Off",
            compact = compact,
            onClick = { onOverlay(PlayerOverlay.Sleep) },
        ) { tint -> Icon(Icons.Rounded.Bedtime, null, Modifier.size(20.dp), tint = tint) }
        Action(
            "Lyrics",
            "Lyrics",
            active = overlay == PlayerOverlay.Lyrics,
            stateText = null,
            compact = compact,
            onClick = { onOverlay(PlayerOverlay.Lyrics) },
        ) { tint -> Icon(Icons.Rounded.Lyrics, null, Modifier.size(22.dp), tint = tint) }
        Action(
            "Queue",
            "Queue",
            active = overlay == PlayerOverlay.Queue,
            stateText = plural(state.queue.size, "track"),
            compact = compact,
            onClick = { onOverlay(PlayerOverlay.Queue) },
        ) { tint -> Icon(Icons.AutoMirrored.Rounded.QueueMusic, null, Modifier.size(22.dp), tint = tint) }
    }
}

/** A round control with its name, or its current value, set small beneath. */
@Composable
private fun RowScope.Action(
    description: String,
    caption: String,
    active: Boolean,
    stateText: String?,
    compact: Boolean,
    onClick: () -> Unit,
    content: @Composable (Color) -> Unit,
) {
    val colors = Slate.colors
    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
        CircleButtonFrame(description, onClick, 44.dp, active = active, stateText = stateText, content = content)
        if (!compact) {
            Text(
                caption,
                Modifier.clearAndSetSemantics { },
                style = Slate.type.small,
                color = if (active) colors.accent else colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
