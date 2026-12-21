package dev.ytlisten.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ytlisten.core.Chapter
import dev.ytlisten.core.Chapters
import dev.ytlisten.ui.common.LocalDeps
import dev.ytlisten.ui.common.formatMs
import dev.ytlisten.ui.common.plural
import dev.ytlisten.ui.common.rememberHaptics
import dev.ytlisten.ui.components.Equalizer
import dev.ytlisten.ui.components.SlateSheet
import dev.ytlisten.ui.components.tappable
import dev.ytlisten.ui.dither.ditherScrollEdges
import dev.ytlisten.ui.theme.Radius
import dev.ytlisten.ui.theme.Slate

/** From this many on, the sheet opens at the queue's height; fewer only take the room they need. */
private const val TALL_FROM = 9

/** Every chapter of the track. Stays open on a tap, to hop around a mix. */
@Composable
internal fun ChaptersSheet(chapters: List<Chapter>, clock: PlaybackClock, playing: Boolean, onDismiss: () -> Unit) {
    val player = LocalDeps.current.player
    val haptics = rememberHaptics()
    val colors = Slate.colors
    val active by remember(chapters, clock) { derivedStateOf { Chapters.indexAt(chapters, clock.positionMs) } }
    val list = rememberLazyListState((active - 1).coerceAtLeast(0))
    val tall = chapters.size >= TALL_FROM

    SlateSheet(onDismiss) { _ ->
        Column(Modifier.fillMaxWidth().then(if (tall) Modifier.fillMaxHeight(0.82f) else Modifier)) {
            PlayerSheetHeader("Chapters", plural(chapters.size, "chapter"))
            LazyColumn(
                Modifier.weight(1f, fill = tall).fillMaxWidth().ditherScrollEdges(list, top = 28.dp, bottom = 28.dp, color = colors.surface),
                list,
                PaddingValues(top = 2.dp, bottom = 8.dp),
            ) {
                itemsIndexed(chapters, key = { _, chapter -> chapter.startMs }) { index, chapter ->
                    val current = index == active
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp)
                            .clip(RoundedCornerShape(Radius.m))
                            .background(if (current) colors.accentWash else colors.surface)
                            .tappable({
                                haptics.tick()
                                player.seekTo(chapter.startMs)
                                clock.positionMs = chapter.startMs
                            }, scale = 0.99f, onClickLabel = "Play from here")
                            .semantics { selected = current }
                            .heightIn(min = 52.dp)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            formatMs(chapter.startMs),
                            Modifier.widthIn(min = 56.dp),
                            style = Slate.type.mono,
                            color = if (current) colors.accent else colors.textTertiary,
                            textAlign = TextAlign.End,
                            maxLines = 1,
                        )
                        Spacer(Modifier.width(16.dp))
                        Text(
                            chapter.title,
                            Modifier.weight(1f),
                            style = Slate.type.bodyStrong,
                            color = if (current) colors.accent else colors.text,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (current) {
                            Spacer(Modifier.width(12.dp))
                            Equalizer(playing)
                        }
                    }
                }
            }
            Box(Modifier.navigationBarsPadding())
        }
    }
}
