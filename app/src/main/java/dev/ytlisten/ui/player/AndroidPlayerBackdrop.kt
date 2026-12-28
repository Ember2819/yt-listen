package dev.ytlisten.ui.player

import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas

/** Draws the first [count] coordinates of [points] in one call; Compose's own version draws them one at a time. */
internal fun DrawScope.drawCells(points: FloatArray, count: Int, paint: Paint) = drawIntoCanvas {
    it.nativeCanvas.drawPoints(points, 0, count, paint.asFrameworkPaint())
}
