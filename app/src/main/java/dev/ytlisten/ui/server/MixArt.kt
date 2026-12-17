package dev.ytlisten.ui.server

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ytlisten.core.ServerMix
import dev.ytlisten.ui.components.tappable
import dev.ytlisten.ui.theme.LocalWallpaper
import dev.ytlisten.ui.theme.Radius
import dev.ytlisten.ui.theme.Slate

@Composable
internal fun MixTile(kind: ServerMix, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier.tappable(onClick, scale = 0.97f)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1.55f), contentAlignment = Alignment.BottomStart) {
            MixArt(kind, Modifier.fillMaxSize())
            Text(kind.title, Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                style = Slate.type.headline.copy(fontSize = 19.sp, lineHeight = 21.sp, fontWeight = FontWeight.Bold),
                color = Color.White)
        }
        val caption = if (LocalWallpaper.current == null) Slate.colors.textSecondary else Slate.colors.text.copy(alpha = 0.9f)
        Text(kind.description, Modifier.padding(top = 6.dp), style = Slate.type.small, color = caption)
    }
}

/** Original sleeve graphics, shared by the server shelf and the mix preview. */
@Composable
internal fun MixArt(kind: ServerMix, modifier: Modifier) {
    val (paper, ink) = when (kind) {
        ServerMix.RANDOM -> Color(0xff3f27ae) to Color(0xffc6fb65)
        ServerMix.REPEAT -> Color(0xff9b123c) to Color(0xffffad88)
        ServerMix.FRESH -> Color(0xff005e58) to Color(0xff76f5de)
        ServerMix.STARRED -> Color(0xff2441aa) to Color(0xffb9dafa)
    }
    Box(modifier.clip(RoundedCornerShape(Radius.s)).background(paper).drawWithCache {
        val unit = size.minDimension
        val pivot = Offset(size.width * 0.71f, size.height * 0.27f)
        val shade = Brush.verticalGradient(0.32f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.68f))
        onDrawBehind {
            when (kind) {
                ServerMix.RANDOM -> repeat(13) { i ->
                    rotate(i * 14f, pivot) {
                        drawOval(ink, pivot - Offset(unit * 0.78f, unit * 0.22f),
                            Size(unit * 1.56f, unit * 0.44f), style = Stroke(unit * 0.014f))
                    }
                }
                ServerMix.REPEAT -> repeat(10) { i ->
                    drawCircle(ink, unit * (0.13f + i * 0.078f), pivot, style = Stroke(unit * (0.058f - i * 0.004f)))
                }
                ServerMix.FRESH -> repeat(12) { i ->
                    rotate(-36f, pivot) {
                        val x = pivot.x + (i - 6) * unit * 0.108f
                        drawRect(ink, Offset(x, pivot.y - unit), Size(unit * (0.019f + 0.006f * i), unit * (1.65f - i * 0.065f)))
                    }
                }
                ServerMix.STARRED -> repeat(16) { i ->
                    rotate(11.25f * i, pivot) {
                        drawOval(ink, pivot - Offset(unit * 0.62f, unit * 0.044f), Size(unit * 1.24f, unit * 0.088f))
                    }
                }
            }
            drawRect(shade)
        }
    })
}
