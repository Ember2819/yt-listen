package dev.ytlisten.ui.player

import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas

/** Draws the first [count] coordinates of [points] in one call. Skiko always draws a whole array, hence the copy. */
internal fun DrawScope.drawCells(points: FloatArray, count: Int, paint: Paint) {
    if (count == 0) return
    drawIntoCanvas { it.nativeCanvas.drawPoints(points.copyOf(count), paint.asFrameworkPaint()) }
}
