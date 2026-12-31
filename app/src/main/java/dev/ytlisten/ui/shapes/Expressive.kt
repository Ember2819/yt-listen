package dev.ytlisten.ui.shapes

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.graphics.shapes.CornerRounding
import androidx.graphics.shapes.Cubic
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.TransformResult
import androidx.graphics.shapes.circle
import androidx.graphics.shapes.rectangle
import androidx.graphics.shapes.star
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * The expressive shape set: soft polygons in the spirit of Material 3's shape library, every one
 * normalized to the unit square so they can be swapped, morphed and spun interchangeably.
 */
object Shapes {
    val Circle: RoundedPolygon = RoundedPolygon.circle(numVertices = 12).normalized()
    val Square: RoundedPolygon = RoundedPolygon.rectangle(2f, 2f, rounding = CornerRounding(0.36f, 0.4f)).normalized()

    /** Square with the gentle corners artwork sits in; morphs cleanly to and from the cookies. */
    val Tile: RoundedPolygon = RoundedPolygon.rectangle(2f, 2f, rounding = CornerRounding(0.22f, 0.2f)).normalized()
    val Cookie4: RoundedPolygon = star(4, inner = 0.72f, round = 0.42f, rotate = 45f)
    val Cookie6: RoundedPolygon = star(6, inner = 0.8f, round = 0.5f)
    val Cookie9: RoundedPolygon = star(9, inner = 0.84f, round = 0.5f)
    val Cookie12: RoundedPolygon = star(12, inner = 0.86f, round = 0.5f)
    val Clover4: RoundedPolygon = star(4, inner = 0.36f, round = 0.62f, innerRound = 0.1f, rotate = 45f)
    val Clover8: RoundedPolygon = star(8, inner = 0.62f, round = 0.36f, innerRound = 0.05f)
    val Sunny: RoundedPolygon = star(8, inner = 0.8f, round = 0.12f)
    val Burst: RoundedPolygon = star(12, inner = 0.74f, round = 0.08f)
    val SoftBurst: RoundedPolygon = star(10, inner = 0.72f, round = 0.22f, innerRound = 0.1f)
    val Flower: RoundedPolygon = star(6, inner = 0.55f, round = 0.48f, innerRound = 0.12f)
    val Pentagon: RoundedPolygon = RoundedPolygon(5, rounding = CornerRounding(0.24f)).let { rotated(it, -90f) }
    val Triangle: RoundedPolygon = RoundedPolygon(3, rounding = CornerRounding(0.3f)).let { rotated(it, -90f) }
    val Gem: RoundedPolygon = RoundedPolygon(6, rounding = CornerRounding(0.28f)).let { rotated(it, 90f) }
    val Pill: RoundedPolygon = RoundedPolygon.rectangle(2f, 1.25f, rounding = CornerRounding(0.62f)).let { rotated(it, -45f) }

    /** The sequence the loading indicator cycles through. */
    val Loading: List<RoundedPolygon> = listOf(SoftBurst, Cookie9, Pentagon, Pill, Sunny, Cookie4, Circle)

    /** A varied set for decorating collections: picked by a stable hash so an item keeps its shape. */
    val Assorted: List<RoundedPolygon> = listOf(Cookie9, Clover4, Square, Sunny, Circle, Cookie4, Flower, Gem)

    /** Only the unmistakably shapely ones, for small marks and icon backings. */
    val Marks: List<RoundedPolygon> = listOf(Cookie9, Clover4, Sunny, Flower, Gem, Cookie4, Pentagon, SoftBurst, Clover8)

    fun pick(key: Any): RoundedPolygon = Assorted[Math.floorMod(key.hashCode(), Assorted.size)]

    fun mark(key: Any): RoundedPolygon = Marks[Math.floorMod(key.hashCode(), Marks.size)]

    private fun star(points: Int, inner: Float, round: Float, innerRound: Float = round, rotate: Float = -90f): RoundedPolygon {
        val polygon = RoundedPolygon.star(
            numVerticesPerRadius = points,
            radius = 1f,
            innerRadius = inner,
            rounding = CornerRounding(round),
            innerRounding = CornerRounding(innerRound),
        )
        return rotated(polygon, rotate)
    }

    private fun rotated(polygon: RoundedPolygon, degrees: Float): RoundedPolygon {
        val radians = Math.toRadians(degrees.toDouble())
        val s = snap(sin(radians))
        val c = snap(cos(radians))
        return polygon.transformed { x, y -> TransformResult(c * x - s * y, s * x + c * y) }.normalized()
    }

    /** Exact right angles, so an upright shape's edges stay straight. */
    private fun snap(value: Double): Float = if (abs(value) < 1.0 / 4096) 0f else value.toFloat()
}

private fun Path.appendCubics(cubics: List<Cubic>, width: Float, height: Float) {
    if (cubics.isEmpty()) return
    moveTo(cubics[0].anchor0X * width, cubics[0].anchor0Y * height)
    for (c in cubics) {
        cubicTo(c.control0X * width, c.control0Y * height, c.control1X * width, c.control1Y * height, c.anchor1X * width, c.anchor1Y * height)
    }
    close()
}

private fun Path.spin(size: Size, degrees: Float) {
    if (degrees == 0f) return
    val matrix = Matrix()
    matrix.translate(size.width / 2f, size.height / 2f)
    matrix.rotateZ(degrees)
    matrix.translate(-size.width / 2f, -size.height / 2f)
    transform(matrix)
}

/** Writes [polygon], scaled to [size] and turned [degrees] about its centre, into [into]. */
fun polygonPath(polygon: RoundedPolygon, size: Size, degrees: Float = 0f, into: Path = Path()): Path {
    into.reset()
    into.appendCubics(polygon.cubics, size.width, size.height)
    into.spin(size, degrees)
    return into
}

/** Writes [morph] at [progress] (0 = start shape, 1 = end shape) into [into]. */
fun morphPath(morph: Morph, progress: Float, size: Size, degrees: Float = 0f, into: Path = Path()): Path {
    into.reset()
    // Outside 0..1 a morph's shape is undefined; springs that overshoot are clamped here.
    into.appendCubics(morph.asCubics(progress.coerceIn(0f, 1f)), size.width, size.height)
    into.spin(size, degrees)
    return into
}

/** A [RoundedPolygon] as a Compose [Shape], for clipping, backgrounds and borders. */
@Immutable
class PolygonShape(private val polygon: RoundedPolygon, private val degrees: Float = 0f) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Generic(polygonPath(polygon, size, degrees))

    override fun equals(other: Any?) = other is PolygonShape && other.polygon == polygon && other.degrees == degrees
    override fun hashCode() = polygon.hashCode() * 31 + degrees.hashCode()
}

/** A frozen frame of a [Morph]. Make a new one per frame inside a graphics layer to animate it. */
class MorphShape(private val morph: Morph, private val progress: Float, private val degrees: Float = 0f) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Generic(morphPath(morph, progress, size, degrees))
}

fun RoundedPolygon.toShape(degrees: Float = 0f): Shape = PolygonShape(this, degrees)
