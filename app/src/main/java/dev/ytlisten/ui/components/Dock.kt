package dev.ytlisten.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import dev.ytlisten.ui.dither.DitherEdge
import dev.ytlisten.ui.dither.DitherTiles
import dev.ytlisten.ui.dither.fineCellPx
import dev.ytlisten.ui.dither.tileBrush
import dev.ytlisten.ui.theme.LocalDitherAccents
import dev.ytlisten.ui.theme.Slate
import kotlin.math.roundToInt

/** Measurements shared by everything that floats at the bottom of the screen. */
object Dock {
    /** Space either side of the floating nav and mini player. */
    val Margin = 16.dp

    /** Space between the floating nav and the system navigation area. */
    val BottomGap = 4.dp
    val NavHeight = 60.dp

    /** Space between the mini player and the nav. */
    val Gap = 6.dp
    val MaxWidth = 520.dp
    // Concentric with the mini player's sleeve: its 10dp inset plus its 7dp corner.
    val CardRadius = 17.dp

    /** How far the solid backdrop rises above the topmost floating element. */
    val Lip = 8.dp

    /** Height of the dithered dissolve above that backdrop. */
    val Ramp = 28.dp

    /** How far above the dock the last row of a list can be scrolled. */
    val Clearance = 28.dp
}

/** The margin either side of a docked element on a screen [width] wide. */
@Composable
fun dockSideInset(width: Dp): Dp {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val bars = WindowInsets.navigationBars
    val system = with(density) { maxOf(bars.getLeft(this, direction), bars.getRight(this, direction)).toDp() }
    return max(Dock.Margin + system, (width - Dock.MaxWidth) / 2)
}

/** Tucks the nav away while a list is being read downwards, and brings it back on the way up. */
@Stable
class DockScrollState(private val threshold: Float) {
    var hidden by mutableStateOf(false)
        private set
    private var travelled = 0f

    fun show() {
        hidden = false
        travelled = 0f
    }

    val connection = object : NestedScrollConnection {
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            // Only movement a list actually made can hide the nav; pulling at the top always shows it.
            val delta = if (consumed.y != 0f) consumed.y else available.y.coerceAtLeast(0f)
            if (delta == 0f) return Offset.Zero
            if (delta > 0f != travelled > 0f) travelled = 0f
            travelled += delta
            if (travelled < -threshold) hidden = true
            else if (travelled > threshold / 2) hidden = false
            return Offset.Zero
        }
    }
}

/** A contextual action bar floating just above the dock, shaped like the mini player. */
@Composable
fun DockedBar(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    val colors = Slate.colors
    val shape = RoundedCornerShape(Dock.CardRadius)
    Row(
        modifier
            // It is drawn with the screen, beneath the dock's backdrop, so it brings its own,
            // reaching down to meet the other.
            .dockBackdrop(colors.bg, LocalDitherAccents.current, lip = 6.dp, below = Dock.Gap + 1.dp)
            .padding(horizontal = Dock.Margin)
            .widthIn(max = Dock.MaxWidth)
            .fillMaxWidth()
            .clip(shape)
            .background(colors.raised)
            .border(Dp.Hairline, colors.hairlineStrong, shape)
            .pointerInput(Unit) { detectTapGestures { } }
            .padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/**
 * Fade the list behind the dock without obscuring the last visible cover.
 */
private fun Modifier.dockBackdrop(
    color: Color,
    dither: Float,
    lip: Dp = 0.dp,
    below: Dp = 0.dp,
    ramp: Dp = Dock.Ramp,
): Modifier = drawWithCache {
    val top = -lip.toPx()
    val fade = Brush.verticalGradient(listOf(color.copy(alpha = 0f), color), top - ramp.toPx(), top)
    val cell = fineCellPx()
    val cells = (ramp.toPx() / cell).roundToInt()
    val dots = if (dither > 0f && cells >= 2) {
        tileBrush(DitherTiles.ramp(color.toArgb(), cell, cells, DitherEdge.Bottom), y = TileMode.Clamp)
    } else null
    val left = -size.width
    val width = size.width * 3
    val dotsHeight = (cells * cell).toFloat()
    val dotsIn = Brush.verticalGradient(0f to Color.Transparent, 0.6f to Color.Black, startY = 0f, endY = dotsHeight)
    onDrawBehind {
        drawRect(color, Offset(left, top), Size(width, size.height - top + below.toPx()))
        if (ramp > 0.dp) drawRect(fade, Offset(left, top - ramp.toPx()), Size(width, ramp.toPx()))
        if (dots != null) {
            translate(left, top - dotsHeight) {
                // The sparsest rows sit over the brightest content, where a lone row of dots reads as a dotted
                // rule; they fade in instead, so the dissolve starts from nothing.
                val area = Rect(0f, 0f, width, dotsHeight)
                drawContext.canvas.saveLayer(area, Paint())
                drawRect(dots, size = area.size, alpha = 0.78f * dither)
                drawRect(dotsIn, size = area.size, blendMode = BlendMode.DstIn)
                drawContext.canvas.restore()
            }
        }
    }
}

/**
 * What the floating controls rest on. Everything under them, [height] up from the bottom edge, is
 * solid, so nothing is ever half-legible between or beside them; content dissolves into it from
 * above over [ramp]. Touches on the solid part stop here rather than reaching hidden rows.
 */
@Composable
fun DockBackdrop(height: Dp, ramp: Dp, modifier: Modifier = Modifier) {
    val colors = Slate.colors
    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            // Runs past the bottom edge so nothing shows through while the strip slides.
            .dockBackdrop(colors.bg, LocalDitherAccents.current, below = height, ramp = ramp)
            .pointerInput(Unit) { detectTapGestures { } },
    )
}
