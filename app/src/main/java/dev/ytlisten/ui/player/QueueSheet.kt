package dev.ytlisten.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ytlisten.core.PlayerState
import dev.ytlisten.core.Track
import dev.ytlisten.core.canSaveQueue
import dev.ytlisten.core.isLiveStream
import dev.ytlisten.core.upNextIndices
import dev.ytlisten.ui.common.LocalApp
import dev.ytlisten.ui.common.LocalDeps
import dev.ytlisten.ui.common.QueuePlaylistDraft
import dev.ytlisten.ui.common.formatDuration
import dev.ytlisten.ui.common.formatTotal
import dev.ytlisten.ui.common.plural
import dev.ytlisten.ui.common.rememberHaptics
import dev.ytlisten.ui.components.Artwork
import dev.ytlisten.ui.components.CircleIconButton
import dev.ytlisten.ui.components.CircleSize
import dev.ytlisten.ui.components.ConfirmDialog
import dev.ytlisten.ui.components.Equalizer
import dev.ytlisten.ui.components.NameDialog
import dev.ytlisten.ui.components.PillButton
import dev.ytlisten.ui.components.PillStyle
import dev.ytlisten.ui.components.SheetAction
import dev.ytlisten.ui.components.SlateSheet
import dev.ytlisten.ui.components.queueKeys
import dev.ytlisten.ui.components.SwipeToRemove
import dev.ytlisten.ui.components.tappable
import dev.ytlisten.ui.dither.ditherScrollEdges
import dev.ytlisten.ui.theme.Motion
import dev.ytlisten.ui.theme.Radius
import dev.ytlisten.ui.theme.Slate
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

private data class QueueEntry(val key: String, val track: Track)

/** The same track may be queued twice, so keys carry an occurrence number. */
private fun entriesOf(queue: List<Track>, occurrences: List<Long>): List<QueueEntry> {
    if (occurrences.size == queue.size && 0L !in occurrences) {
        return queue.mapIndexed { index, track -> QueueEntry(occurrences[index].toString(), track) }
    }
    val seen = HashMap<String, Int>()
    return queue.map { track ->
        val n = seen.merge(track.id, 1, Int::plus)
        QueueEntry("${track.id}#$n", track)
    }
}

@Composable
internal fun QueueSheet(state: PlayerState, onDismiss: () -> Unit) {
    val player = LocalDeps.current.player
    val app = LocalApp.current
    val haptics = rememberHaptics()
    val colors = Slate.colors
    val published = remember(state.queue, state.queueOccurrences) { entriesOf(state.queue, state.queueOccurrences) }
    val entryKeys = remember(published) { published.map { it.key } }
    var dragEntries by remember { mutableStateOf(published) }
    var dragged by remember { mutableStateOf<String?>(null) }
    var dragFrom by remember { mutableIntStateOf(-1) }
    var dragQueue by remember { mutableStateOf<PlayerState?>(null) }
    val entries = if (dragged != null) dragEntries else published
    var confirmingClear by remember(entryKeys, state.currentIndex, state.queueRevision) {
        mutableStateOf<PlayerState?>(null)
    }
    var actionTarget by remember(entryKeys, state.queueRevision) { mutableStateOf<String?>(null) }
    var savingAsPlaylist by remember { mutableStateOf<QueuePlaylistDraft?>(null) }

    val listState = rememberLazyListState((state.currentIndex - 1).coerceAtLeast(0))
    val reorder = rememberReorderableLazyListState(listState) { from, to ->
        if (from.index in entries.indices && to.index in entries.indices) {
            dragEntries = entries.toMutableList().apply { add(to.index, removeAt(from.index)) }
            haptics.tick()
        }
    }
    val currentKey = entryKeys.getOrNull(state.currentIndex)
    val upcoming = upNextIndices(state.queue.size, state.currentIndex)
    val canSave = remember(state.queue.size, state.queueOccurrences, state.queueRevision) { state.canSaveQueue() }
    val ahead = remember(state.queue, upcoming) {
        upcoming.sumOf { state.queue[it].durationSec.coerceAtLeast(0) }
    }

    SlateSheet(onDismiss) { _ ->
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.82f)) {
            PlayerSheetHeader("Queue", plural(state.queue.size, "track") + if (ahead > 0) " · ${formatTotal(ahead)} up next" else "") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircleIconButton(
                        Icons.AutoMirrored.Rounded.PlaylistAdd,
                        "Save queue as playlist",
                        {
                            if (savingAsPlaylist == null) savingAsPlaylist = app.draftQueuePlaylist(state)
                        },
                        size = CircleSize.S,
                        enabled = canSave && dragged == null,
                    )
                    if (!upcoming.isEmpty()) {
                        PillButton(
                            "Clear up next",
                            { confirmingClear = state },
                            style = PillStyle.Ghost,
                            enabled = dragged == null,
                            compact = true,
                        )
                    }
                }
            }
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth().ditherScrollEdges(listState, top = 28.dp, bottom = 28.dp, color = colors.surface),
                listState,
                PaddingValues(top = 2.dp, bottom = 8.dp),
            ) {
                itemsIndexed(entries, key = { _, entry -> entry.key }) { index, entry ->
                    ReorderableItem(reorder, key = entry.key) { isDragging ->
                        val isCurrent = entry.key == currentKey
                        // Tracks already played step back, so the eye lands on what's playing and what's next.
                        val played = !isCurrent && index < state.currentIndex && !isDragging
                        val lift by animateFloatAsState(if (isDragging) 1f else 0f, Motion.snappy(), label = "lift")
                        SwipeToRemove(
                            onRemove = { player.removeFromQueue(index, state) },
                            enabled = !isCurrent && !isDragging,
                            modifier = Modifier.graphicsLayer {
                                scaleX = 1f + 0.015f * lift
                                scaleY = 1f + 0.015f * lift
                            },
                        ) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .background(colors.surface)
                                    .padding(horizontal = 8.dp)
                                    .clip(RoundedCornerShape(Radius.m))
                                    .background(
                                        when {
                                            isDragging -> colors.high
                                            isCurrent -> colors.accentWash
                                            else -> colors.surface
                                        },
                                    )
                                    .queueKeys(
                                        move = { delta ->
                                            if (!isDragging && index + delta in entries.indices) {
                                                player.moveInQueue(index, index + delta, state)
                                            }
                                        },
                                        remove = { if (!isCurrent && !isDragging) player.removeFromQueue(index, state) },
                                    )
                                    .tappable(
                                        { player.skipToQueueIndex(index) }, scale = 0.99f, onClickLabel = "Play",
                                        onSecondaryClick = { if (!isDragging) actionTarget = entry.key },
                                    )
                                    .semantics {
                                        if (isCurrent) selected = true
                                        customActions = buildList {
                                            if (index > 0) add(CustomAccessibilityAction("Move up") { player.moveInQueue(index, index - 1, state); true })
                                            if (index < entries.lastIndex) add(CustomAccessibilityAction("Move down") { player.moveInQueue(index, index + 1, state); true })
                                        }
                                    }
                                    .padding(start = 12.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                                        Artwork(
                                            entry.track.thumbnailUrl,
                                            Modifier.fillMaxSize().graphicsLayer { alpha = if (played) 0.5f else 1f },
                                        )
                                        if (isCurrent) {
                                            Box(
                                                Modifier.fillMaxSize().clip(RoundedCornerShape(Radius.s)).background(colors.bg.copy(alpha = 0.72f)),
                                                contentAlignment = Alignment.Center,
                                            ) { Equalizer(state.isPlaying) }
                                        }
                                    }
                                    Spacer(Modifier.width(14.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            entry.track.title,
                                            style = Slate.type.bodyStrong,
                                            color = when {
                                                isCurrent -> colors.accent
                                                played -> colors.textSecondary
                                                else -> colors.text
                                            },
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            entry.track.channelName,
                                            style = Slate.type.small,
                                            color = if (played) colors.textTertiary else colors.textSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        if (entry.track.isLiveStream) "Live" else formatDuration(entry.track.durationSec),
                                        style = Slate.type.mono,
                                        color = if (isCurrent) colors.accent else colors.textTertiary,
                                        maxLines = 1,
                                    )
                                }
                                Box(
                                    Modifier
                                        .size(48.dp)
                                        .draggableHandle(
                                            onDragStarted = {
                                                dragEntries = published
                                                dragQueue = state
                                                dragged = entry.key
                                                dragFrom = entries.indexOfFirst { it.key == entry.key }
                                                haptics.longPress()
                                            },
                                            onDragStopped = {
                                                val to = entries.indexOfFirst { it.key == dragged }
                                                val expected = dragQueue
                                                if (expected != null && dragFrom >= 0 && to >= 0 && to != dragFrom) {
                                                    player.moveInQueue(dragFrom, to, expected)
                                                }
                                                dragQueue = null
                                                dragged = null
                                                haptics.confirm()
                                            },
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(Icons.Rounded.DragHandle, "Drag to reorder", Modifier.size(20.dp), tint = colors.textTertiary)
                                }
                            }
                        }
                    }
                }
            }
            Box(Modifier.navigationBarsPadding())
        }
    }
    actionTarget?.let { key ->
        val index = entryKeys.indexOf(key)
        if (index >= 0) {
            SlateSheet({ actionTarget = null }) { close ->
                Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                    Text(published[index].track.title, Modifier.padding(12.dp), style = Slate.type.headline,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val pause = index == state.currentIndex && (state.isPlaying || state.isBuffering)
                    SheetAction(if (pause) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (pause) "Pause" else "Play", {
                        close {
                            actionTarget = null
                            if (index == state.currentIndex) player.playPause() else player.skipToQueueIndex(index)
                        }
                    })
                    if (index > 0) SheetAction(Icons.Rounded.ArrowUpward, "Move up", {
                        close { actionTarget = null; player.moveInQueue(index, index - 1, state) }
                    })
                    if (index < published.lastIndex) SheetAction(Icons.Rounded.ArrowDownward, "Move down", {
                        close { actionTarget = null; player.moveInQueue(index, index + 1, state) }
                    })
                    if (index != state.currentIndex) SheetAction(Icons.Rounded.RemoveCircleOutline, "Remove from queue", {
                        close { actionTarget = null; player.removeFromQueue(index, state) }
                    }, danger = true)
                }
            }
        }
    }
    confirmingClear?.let { expected ->
        val count = state.queue.size - upcoming.first
        ConfirmDialog(
            title = "Clear up next?",
            body = "Remove ${plural(count, "track")} after the current track?",
            confirmLabel = "Clear",
            onConfirm = { player.clearUpNext(expected) },
            onDismiss = { confirmingClear = null },
            danger = true,
        )
    }
    savingAsPlaylist?.let { draft ->
        DisposableEffect(app, draft) {
            onDispose { app.dismissQueuePlaylist(draft) }
        }
        val queueChanged = !draft.matches(state)
        NameDialog(
            title = "Save queue as playlist",
            confirmLabel = "Save",
            onConfirm = { app.saveQueueAsPlaylist(draft, it) },
            onDismiss = { savingAsPlaylist = null },
            placeholder = "Playlist name",
            hint = "Saves the whole queue in order. Repeated tracks appear once.",
            error = { if (queueChanged) "Queue changed. Open the save dialog again." else null },
        )
    }
}

/**
 * The player sheets' header: a title with a quiet line of detail beneath it, and an optional action on the right.
 * Sentence case and plain text, so the sheet's content leads rather than a badge.
 */
@Composable
internal fun PlayerSheetHeader(title: String, detail: String?, action: (@Composable () -> Unit)? = null) {
    FlowRow(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 20.dp, end = 8.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.End,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, Modifier.semantics { heading() }, style = Slate.type.title, color = Slate.colors.text, maxLines = 1)
            if (!detail.isNullOrEmpty()) {
                Text(detail, style = Slate.type.small, color = Slate.colors.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        action?.invoke()
    }
}
