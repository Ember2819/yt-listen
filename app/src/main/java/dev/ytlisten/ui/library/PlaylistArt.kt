package dev.ytlisten.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ytlisten.core.Track
import dev.ytlisten.ui.components.Artwork
import dev.ytlisten.ui.theme.Radius
import dev.ytlisten.ui.theme.Slate

@Composable
internal fun PlaylistPin() {
    Icon(Icons.Rounded.PushPin, "Pinned", Modifier.size(14.dp), tint = Slate.colors.accent)
}

/** A 2×2 mosaic once there are four tracks, a single cover before that. */
@Composable
fun PlaylistArt(tracks: List<Track>, modifier: Modifier = Modifier, radius: Dp = Radius.s) {
    PlaylistCoverArt(List(minOf(4, tracks.size)) { tracks[it].thumbnailUrl }, modifier, radius)
}

@Composable
internal fun PlaylistCoverArt(covers: List<String?>, modifier: Modifier = Modifier, radius: Dp = Radius.s) {
    val shape = RoundedCornerShape(radius)
    val colors = Slate.colors
    Box(modifier.clip(shape).background(colors.raised).border(Dp.Hairline, colors.hairline, shape)) {
        when {
            covers.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(Icons.AutoMirrored.Rounded.QueueMusic, null, Modifier.fillMaxSize(0.4f), tint = colors.textTertiary)
            }
            covers.size < 4 -> Artwork(covers.first(), Modifier.fillMaxSize(), RoundedCornerShape(0.dp))
            else -> Column(Modifier.fillMaxSize()) {
                repeat(2) { row ->
                    Row(Modifier.weight(1f).fillMaxWidth()) {
                        repeat(2) { column ->
                            Artwork(covers[row * 2 + column], Modifier.weight(1f).fillMaxHeight(), RoundedCornerShape(0.dp))
                        }
                    }
                }
            }
        }
    }
}
