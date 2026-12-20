package dev.ytlisten.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.ytlisten.ui.dither.DitherEdge
import dev.ytlisten.ui.dither.DitherTiles
import dev.ytlisten.ui.dither.fineCellPx
import dev.ytlisten.ui.dither.rememberArtSample
import dev.ytlisten.ui.dither.tileBrush
import dev.ytlisten.ui.shapes.Shapes
import dev.ytlisten.ui.theme.LocalDither
import dev.ytlisten.ui.theme.LocalReduceMotion
import dev.ytlisten.ui.theme.Motion
import dev.ytlisten.ui.theme.Radius
import dev.ytlisten.ui.theme.Slate
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * One thing a song menu can do. [short] names it on a quick-action tile, [label] in the list; [description] is
 * what accessibility services read, when the label alone would not say what happens.
 */
internal class SongAction(
    val icon: ImageVector,
    val label: String,
    val onClick: () -> Unit,
    val short: String = label,
    val description: String = label,
    /** A toggle that is on: filled on its tile. */
    val active: Boolean? = null,
    val danger: Boolean = false,
    val enabled: Boolean = true,
    val detail: String? = null,
)

/**
 * The menu for a song (in the library, a playlist, search results or Now playing): the song itself up top over
 * a wash of its artwork's colour, the four most useful actions as tiles, the rest in a list, and anything
 * destructive set apart at the bottom. The first four of [actions] become tiles.
 */
@Composable
internal fun SongMenu(
    artwork: String?,
    seed: String,
    title: String,
    subtitle: String,
    meta: String?,
    actions: List<SongAction>,
    danger: List<SongAction> = emptyList(),
) {
    val tiles = actions.take(TILES)
    val rest = actions.drop(TILES)
    val colors = Slate.colors
    val intensity = LocalDither.current
    val sample = rememberArtSample(artwork, seed)
    val tone = remember(sample, colors) { sample?.tone(colors) ?: colors.accent }
    val scroll = rememberScrollState()
    var header by remember { mutableIntStateOf(0) }
    Box {
        // Behind the scrolling content rather than in it, so it can reach up under the sheet's handle.
        if (intensity > 0f && header > 0) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(with(LocalDensity.current) { header.toDp() })
                    .offset { IntOffset(0, -scroll.value) }
                    .toneWash(tone, intensity),
            )
        }
        Column(Modifier.verticalScroll(scroll).navigationBarsPadding()) {
            SongMenuHeader(artwork, title, subtitle, meta, tone, Modifier.onSizeChanged { header = it.height })
            SongMenuBody(tiles, rest, danger)
        }
    }
}

@Composable
private fun SongMenuBody(tiles: List<SongAction>, rest: List<SongAction>, danger: List<SongAction>) {
    Column {
        if (tiles.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 10.dp).padding(top = 2.dp, bottom = 6.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                tiles.forEach { QuickAction(it, Modifier.weight(1f)) }
                // Keep tiles the same width when there are fewer than four.
                repeat(TILES - tiles.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        if (rest.isNotEmpty()) MenuGroup(rest)
        if (danger.isNotEmpty()) MenuGroup(danger)
        Spacer(Modifier.height(12.dp))
    }
}

private const val TILES = 4

@Composable
private fun SongMenuHeader(
    artwork: String?,
    title: String,
    subtitle: String,
    meta: String?,
    tone: Color,
    modifier: Modifier = Modifier,
) {
    val colors = Slate.colors
    Row(
        modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = HeaderBottom),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(artwork, Modifier.size(76.dp), RoundedCornerShape(Radius.s))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = Slate.type.title, color = colors.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(3.dp))
            Text(subtitle, style = Slate.type.small, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (meta != null) {
                Spacer(Modifier.height(8.dp))
                Overline(meta, color = tone)
            }
        }
    }
}

/**
 * The artwork's colour, faint and flat across the top of the sheet (under its handle too, so it starts at the
 * sheet's own edge) and behind the header's text, then dissolving into the sheet through Bayer-dithered cells in
 * the space below the text. No text sits on scattered cells, and the wash has no edge of its own.
 */
private fun Modifier.toneWash(tone: Color, intensity: Float): Modifier = drawWithCache {
    // Whole pixels throughout, so the cells stay crisp.
    val handle = 24.dp.roundToPx().toFloat()
    val cell = fineCellPx()
    val fadeCells = (WashFade.toPx() / cell).roundToInt().coerceIn(2, 256)
    val fade = fadeCells * cell.toFloat()
    // From the top of the sheet to where the text ends.
    val flat = handle + (size.height - HeaderBottom.roundToPx()).coerceAtLeast(0f)
    val brush = tileBrush(DitherTiles.ramp(tone.toArgb(), cell, fadeCells, DitherEdge.Top), y = TileMode.Clamp)
    val alpha = (if (tone.luminance() > 0.5f) 0.12f else 0.09f) * (0.6f + 0.4f * intensity)
    // The sheet's handle (a 40 x 5 dp pill centred in the 24 dp above the content) stays clean.
    val grip = Path().apply {
        addRoundRect(
            RoundRect(
                Rect(Offset(size.width / 2f - 20.dp.toPx(), -handle / 2f - 2.5.dp.toPx()), Size(40.dp.toPx(), 5.dp.toPx())),
                CornerRadius(2.5.dp.toPx()),
            ),
        )
    }
    onDrawBehind {
        clipPath(grip, ClipOp.Difference) {
            drawRect(tone, Offset(0f, -handle), Size(size.width, flat), alpha = alpha)
            // Starts a whole number of pixels on from the flat part, so the two meet without a seam.
            translate(0f, -handle + flat) { drawRect(brush, size = Size(size.width, fade), alpha = alpha) }
        }
    }
}

/** Space under the header's text, where its wash dissolves. */
private val HeaderBottom = 18.dp

/** How far the header's wash takes to dissolve: a little past the header, where the dots are too sparse to see. */
private val WashFade = 40.dp

private fun Color.luminance(): Float = 0.2126f * red + 0.7152f * green + 0.0722f * blue

@Composable
private fun QuickAction(item: SongAction, modifier: Modifier = Modifier) {
    val colors = Slate.colors
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val turn by animateFloatAsState(if (pressed) 45f else 0f, Motion.springy(), label = "tileTurn")
    val on = item.active == true
    val fill by animateColorAsState(
        when {
            !item.enabled -> colors.high
            on -> colors.accent
            else -> colors.accentWash
        },
        label = "tileFill",
    )
    val glyph = when {
        !item.enabled -> colors.textTertiary
        on -> colors.onAccent
        else -> colors.accent
    }
    val path = remember { Path() }
    val pop = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    val still = LocalReduceMotion.current
    Column(
        modifier
            .clip(RoundedCornerShape(Radius.m))
            .clickable(source, LocalIndication.current, enabled = item.enabled, role = Role.Button) {
                if (item.active != null && !still) scope.launch {
                    pop.snapTo(0.72f)
                    pop.animateTo(1f, Motion.bouncy())
                }
                item.onClick()
            }
            .semantics {
                contentDescription = item.description
                if (item.active != null) stateDescription = if (on) "On" else "Off"
            }
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(54.dp)
                .pressScale(source, 0.92f)
                .drawBehind { drawPolygon(Shapes.Cookie9, fill, path, turn) },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                item.icon,
                null,
                Modifier.size(23.dp).graphicsLayer {
                    scaleX = pop.value
                    scaleY = pop.value
                },
                tint = glyph,
            )
        }
        Spacer(Modifier.height(7.dp))
        Text(
            item.short,
            Modifier.padding(horizontal = 2.dp).clearAndSetSemantics { },
            style = Slate.type.small,
            color = if (item.enabled) colors.text else colors.textTertiary,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * A rounded group of rows, divided by hairlines that start where the labels do. Set off from the sheet by its
 * fill alone: a raised step in the dark, a recessed one in the light, where white on near-white would vanish.
 */
@Composable
private fun MenuGroup(items: List<SongAction>) {
    val colors = Slate.colors
    val shape = RoundedCornerShape(Radius.l)
    Column(
        Modifier
            .padding(horizontal = 12.dp, vertical = 5.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(if (colors.isDark) colors.raised else colors.bg),
    ) {
        items.forEachIndexed { index, item ->
            MenuRow(item)
            if (index < items.lastIndex) Hairline(Modifier.padding(start = 54.dp))
        }
    }
}

@Composable
private fun MenuRow(item: SongAction) {
    val colors = Slate.colors
    val source = remember { MutableInteractionSource() }
    val tint = when {
        !item.enabled -> colors.textTertiary
        item.danger -> colors.danger
        else -> colors.text
    }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(source, LocalIndication.current, enabled = item.enabled, role = Role.Button, onClick = item.onClick)
            .semantics { if (item.description != item.label) contentDescription = item.description }
            .padding(start = 18.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            item.icon,
            null,
            Modifier.size(20.dp).pressScale(source, 0.86f),
            tint = when {
                !item.enabled -> colors.textTertiary
                item.danger -> colors.danger
                else -> colors.textSecondary
            },
        )
        Spacer(Modifier.width(16.dp))
        Text(item.label, Modifier.weight(1f), style = Slate.type.body, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (item.detail != null) {
            Spacer(Modifier.width(8.dp))
            Text(item.detail, style = Slate.type.mono, color = colors.textTertiary, maxLines = 1)
        }
    }
}
