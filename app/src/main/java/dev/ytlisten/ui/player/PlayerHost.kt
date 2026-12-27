package dev.ytlisten.ui.player

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ytlisten.core.Chapter
import dev.ytlisten.core.PlayerState
import dev.ytlisten.core.Track
import dev.ytlisten.ui.common.LocalDeps
import dev.ytlisten.ui.components.Artwork
import dev.ytlisten.ui.components.Dock
import dev.ytlisten.ui.components.TrackActionsSheet
import dev.ytlisten.ui.components.dockSideInset
import dev.ytlisten.ui.dither.rememberArtSample
import dev.ytlisten.ui.dither.rememberVisualizer
import dev.ytlisten.ui.theme.LocalReduceMotion
import dev.ytlisten.ui.theme.LocalVisualizerEnabled
import dev.ytlisten.ui.theme.Motion
import dev.ytlisten.ui.theme.Slate
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

val MiniPlayerHeight = 64.dp
private val MiniArtSize = 44.dp
private val MiniArtStart = 10.dp

internal enum class PlayerOverlay { None, Queue, Sleep, Speed, Lyrics, Chapters, Menu }

private data class ArtKey(val id: String, val url: String?)

/** [track]'s chapters, starting from none for each track. */
@Composable
private fun rememberChapters(track: Track): List<Chapter> {
    val repository = LocalDeps.current.chapters
    return key(track.id) {
        // A restored item can reach the player before Room supplies its local audio and duration.
        val source = remember(repository, track.localPath, track.durationSec) { repository.chapters(track) }
        val chapters by source.collectAsStateWithLifecycle(emptyList())
        chapters
    }
}

/** Player state without the fields that tick. */
@Composable
internal fun rememberPlayerSummary(): PlayerState {
    val player = LocalDeps.current.player
    val flow = remember(player) {
        player.state.map { it.copy(positionMs = 0, bufferedMs = 0) }.distinctUntilChanged()
    }
    val state by flow.collectAsStateWithLifecycle(remember(player) { player.state.value.copy(positionMs = 0, bufferedMs = 0) })
    return state
}

/** The sheet's outline: the floating mini player's rounded card at 0, the whole window at 1. */
private class SheetMorph(
    private val progress: Float,
    private val side: Float,
    private val miniHeight: Float,
    private val radius: Float,
) : Shape {
    fun card(size: Size): RoundRect {
        val inset = side * (1f - progress)
        return RoundRect(
            Rect(inset, 0f, size.width - inset, lerp(miniHeight, size.height, progress)),
            CornerRadius(radius * (1f - progress)),
        )
    }

    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rounded(card(size))
}

/**
 * The mini player and the full Now Playing screen as one sheet. Collapsed it is a card floating
 * above the nav; dragged up, the card grows into the screen. A single piece of artwork is
 * interpolated between the two layouts entirely in the layer phase.
 *
 * [dockBottom] is the current gap in pixels under the mini player and is read while drawing, so
 * the card can follow the nav as it hides. [restingDockBottom] is that gap with the nav showing.
 */
@Composable
internal fun PlayerHost(
    sheet: PlayerSheetState,
    dockBottom: () -> Float,
    restingDockBottom: Float,
    modifier: Modifier = Modifier,
    overlayState: MutableState<PlayerOverlay> = rememberSaveable { mutableStateOf(PlayerOverlay.None) },
) {
    val state = rememberPlayerSummary()
    var overlay by overlayState
    val shownOverlay = overlay
    val dismissOverlay: () -> Unit = { if (overlay == shownOverlay) overlay = PlayerOverlay.None }
    // The queue can open before the controller publishes its first track and then update in place.
    if (shownOverlay == PlayerOverlay.Queue) QueueSheet(state, dismissOverlay)

    val current = state.current
    // Declared before any early return so the first appearance animates in too.
    val presence = animateFloatAsState(if (current != null) 1f else 0f, Motion.gentle(), label = "presence")
    val gone by remember { derivedStateOf { presence.value < 0.01f } }
    // Keep the last track around so the sheet can animate away after the queue empties.
    var last by remember { mutableStateOf<Track?>(null) }
    if (current != null) last = current
    val track = current ?: last ?: return
    if (current == null && gone) {
        if (shownOverlay != PlayerOverlay.None && shownOverlay != PlayerOverlay.Queue) {
            LaunchedEffect(shownOverlay) { dismissOverlay() }
        }
        return
    }

    val player = LocalDeps.current.player
    val clock = rememberPlaybackClock(player)
    val colors = Slate.colors
    val chapters = rememberChapters(track)

    val showFull by remember(sheet) { derivedStateOf { sheet.progress > 0.001f } }
    val showMini by remember(sheet) { derivedStateOf { sheet.progress < 0.98f } }
    val resting by remember(sheet) { derivedStateOf { sheet.progress > 0.999f } }

    // Composed only while open, so it registers last and outranks handlers on the screens beneath.
    if (sheet.expanded && current != null) {
        PredictiveBackHandler(enabled = shownOverlay != PlayerOverlay.Queue) { events ->
            try {
                events.collect { sheet.peek(it.progress) }
                sheet.collapse()
            } catch (e: CancellationException) {
                sheet.expand()
                throw e
            }
        }
    }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val width = constraints.maxWidth.toFloat()
        val height = constraints.maxHeight.toFloat()
        val miniHeight = with(density) { MiniPlayerHeight.toPx() }
        sheet.travel = (height - restingDockBottom - miniHeight).coerceAtLeast(1f)
        val side = dockSideInset(maxWidth)
        val sidePx = with(density) { side.toPx() }
        val radiusPx = with(density) { Dock.CardRadius.toPx() }

        // Where the full layout wants the artwork. Estimated until it has been measured.
        val statusTop = with(density) { WindowInsets.statusBars.asPaddingValues().calculateTopPadding().toPx() }
        val estimate = with(density) {
            val side = (minOf(width, height * 0.9f) - 48.dp.toPx()).coerceAtLeast(1f)
            val left = (width - side) / 2f
            val top = statusTop + 72.dp.toPx()
            Rect(left, top, left + side, top + side)
        }
        var measured by remember(width, height) { mutableStateOf<Rect?>(null) }
        val slot = measured ?: estimate
        val swipe = remember { ArtSwipe() }
        val paused = animateFloatAsState(if (state.isPlaying || state.isBuffering) 1f else 0.93f, Motion.gentle(), label = "artScale")

        val drag = rememberDraggableState { sheet.dragBy(it) }
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val below = dockBottom()
                    translationY = lerp(height - below - miniHeight, 0f, sheet.progress) +
                        (1f - presence.value) * (miniHeight + below)
                    // Clipping also keeps touches beside and below the card from landing on it.
                    shape = SheetMorph(sheet.progress, sidePx, miniHeight, radiusPx)
                    clip = true
                }
                .draggable(
                    drag,
                    Orientation.Vertical,
                    onDragStopped = { sheet.settle(it) },
                )
                .drawWithContent {
                    drawContent()
                    // The card's hairline, gone as soon as it starts to open.
                    val line = (1f - sheet.progress * 4f).coerceIn(0f, 1f)
                    if (line <= 0f) return@drawWithContent
                    val card = SheetMorph(sheet.progress, sidePx, miniHeight, radiusPx).card(size)
                    drawRoundRect(
                        colors.hairlineStrong,
                        Offset(card.left + 0.5f, card.top + 0.5f),
                        Size(card.width - 1f, card.height - 1f),
                        card.topLeftCornerRadius,
                        Stroke(1f),
                        alpha = line,
                    )
                }
                .semantics { if (sheet.expanded) paneTitle = "Now playing" },
        ) {
            Box(
                Modifier.fillMaxSize().drawBehind {
                    drawRect(lerp(colors.raised, colors.bg, (sheet.progress * 2.5f).coerceIn(0f, 1f)))
                },
            )
            if (showFull) {
                val live = resting && state.isPlaying && overlay == PlayerOverlay.None &&
                    LocalVisualizerEnabled.current && !LocalReduceMotion.current
                val levels = rememberVisualizer(live)
                val sample = rememberArtSample(track.thumbnailUrl, track.id)
                PlayerBackdrop(
                    sample, levels, slot,
                    Modifier.graphicsLayer { alpha = ((sheet.progress - 0.05f) * 1.6f).coerceIn(0f, 1f) },
                )
            }

            // The shared artwork: one node, moved and scaled between the two layouts.
            Box(
                Modifier
                    .size(with(density) { slot.width.toDp() }, with(density) { slot.height.toDp() })
                    .graphicsLayer {
                        val p = sheet.progress
                        val miniSide = MiniArtSize.toPx()
                        val fullScale = paused.value
                        val side = lerp(miniSide, slot.width * fullScale, p)
                        val inset = slot.width * (1f - fullScale) / 2f
                        val scale = side / slot.width
                        transformOrigin = TransformOrigin(0f, 0f)
                        scaleX = scale
                        scaleY = scale
                        translationX = lerp(sidePx + MiniArtStart.toPx(), slot.left + inset, p) + swipe.offset * p
                        translationY = lerp((miniHeight - miniSide) / 2f, slot.top + inset, p)
                        alpha = 1f - (abs(swipe.offset) / width).coerceIn(0f, 1f) * p
                        rotationZ = swipe.offset / width * 4f * p
                        // Interpolate the visible radius, compensating for this layer's scale.
                        shape = RoundedCornerShape(lerp(7.dp.toPx(), ArtRadius.toPx(), p) / scale)
                        clip = true
                    },
            ) {
                Crossfade(ArtKey(track.id, track.thumbnailUrl), Modifier.fillMaxSize(), tween(210), label = "sleeve") { key ->
                    Artwork(key.url, Modifier.fillMaxSize(), RoundedCornerShape(0.dp))
                }
            }

            if (showFull) {
                NowPlaying(
                    state = state,
                    track = track,
                    clock = clock,
                    chapters = chapters,
                    swipe = swipe,
                    onSlot = { if (it.width > 0f && it != measured) measured = it },
                    onCollapse = sheet::collapse,
                    overlay = overlay,
                    onOverlay = { overlay = it },
                    modifier = Modifier.graphicsLayer {
                        val p = sheet.progress
                        alpha = ((p - 0.4f) / 0.6f).coerceIn(0f, 1f)
                        translationY = (1f - p) * 56.dp.toPx()
                    },
                )
            }
            if (showMini) {
                MiniPlayer(
                    state = state,
                    track = track,
                    clock = clock,
                    onExpand = sheet::expand,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = side)
                        .height(MiniPlayerHeight)
                        .graphicsLayer { alpha = (1f - sheet.progress * 4f).coerceIn(0f, 1f) },
                )
            }
        }
    }

    when (shownOverlay) {
        PlayerOverlay.None, PlayerOverlay.Queue -> Unit
        PlayerOverlay.Sleep -> SleepTimerSheet(state, dismissOverlay)
        PlayerOverlay.Speed -> SpeedSheet(state, dismissOverlay)
        PlayerOverlay.Lyrics -> LyricsSheet(track, clock, state.isPlaying || state.isBuffering, dismissOverlay)
        PlayerOverlay.Chapters ->
            if (chapters.isNotEmpty()) ChaptersSheet(chapters, clock, state.isPlaying, dismissOverlay)
            // On to a track without any.
            else LaunchedEffect(Unit) { dismissOverlay() }
        PlayerOverlay.Menu -> TrackActionsSheet(track, onDismiss = dismissOverlay, showQueueActions = false)
    }
}
