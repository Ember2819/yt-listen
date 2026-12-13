package dev.ytlisten.ui.dither

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import dev.ytlisten.ui.theme.LocalDither
import dev.ytlisten.ui.theme.LocalReduceMotion
import dev.ytlisten.ui.theme.Slate
import dev.ytlisten.ui.theme.SlateColors
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private data class Tones(val base: Color, val mid: Color, val tint: Color)

private fun tonesFor(sample: ArtSample, colors: SlateColors): Tones {
    val tint = sample.tone(colors)
    val slate = if (colors.isDark) lerp(colors.surface, colors.raised, 0.6f) else colors.high
    return Tones(colors.bg, lerp(slate, tint, 0.35f), tint)
}

private const val BACKDROP_SHADER = """
    uniform shader art;
    uniform float2 resolution;
    uniform float2 artSize;
    uniform float cell;
    uniform float time;
    uniform float amount;
    uniform float bands[12];
    uniform float bass;
    uniform float energy;
    uniform float pulse;
    uniform float beatAge;
    uniform float4 artBox;
    uniform float artRadius;
    uniform float reach;
    layout(color) uniform half4 tone0;
    layout(color) uniform half4 tone1;
    layout(color) uniform half4 tone2;
    ${Bayer.AGSL}
    float roundBox(float2 p, float2 b, float r) {
        float2 q = abs(p) - b + r;
        return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
    }
    half4 main(float2 fragCoord) {
        float2 q = floor(fragCoord / cell);
        float2 p = (q + 0.5) * cell;
        float2 uv = p / resolution;
        // The low end breathes the whole picture: it swells on the kick and settles between.
        float zoom = 1.0 + bass * 0.07 + pulse * 0.035;
        float cover = max(resolution.x / artSize.x, resolution.y / artSize.y) * 1.2 * zoom;
        float2 drift = float2(sin(time * 0.13), cos(time * 0.089)) * resolution.x * 0.11;
        float a = sin(time * 0.047) * 0.22;
        float2 d = p - resolution * float2(0.5, 0.38);
        d = float2(d.x * cos(a) - d.y * sin(a), d.x * sin(a) + d.y * cos(a));
        float2 s = (d + drift) / cover + artSize * 0.5;
        half3 c = art.eval(s).rgb;
        float lum = smoothstep(0.04, 0.82, float(dot(c, half3(0.299, 0.587, 0.114))));
        float fall = 1.0 - smoothstep(0.12, 0.86, uv.y);
        float v = (0.16 + lum * 0.92) * fall * 1.75 * (1.0 + pulse * 0.22);

        // The music draws a shape round the artwork: a dithered contour whose bumps follow the
        // spectrum (bass at the top, treble at the bottom, mirrored), with a calm moat inside it.
        // Each beat sends a ring outwards. Drawn in whole tones so it reads on any backdrop.
        float b = bayer8(q);
        float2 rel = p - artBox.xy;
        float outside = roundBox(rel, artBox.zw, artRadius);
        float presence = clamp(energy * 10.0, 0.0, 1.0);
        float mark = 0.0;
        if (artBox.z > 0.0 && outside > 0.0 && presence + pulse > 0.001) {
            float u = abs(atan(rel.x, -rel.y)) / 3.14159265;
            float f = u * 11.0;
            float level = 0.0;
            for (int i = 0; i < 12; i++) {
                level += bands[i] * max(0.0, 1.0 - abs(f - float(i)));
            }
            float edge = reach * (0.14 + 0.86 * level) * presence;
            if (outside < edge) v *= mix(1.0, 0.35, presence);
            float line = 1.0 - smoothstep(cell * 0.8, cell * 2.6, abs(outside - edge));
            mark = max(mark, line * presence);
            float radius = beatAge * reach * 4.2;
            float ring = 1.0 - smoothstep(cell * 0.6, cell * 2.2, abs(outside - radius));
            mark = max(mark, ring * pulse * (1.0 - smoothstep(reach * 0.6, reach * 2.4, radius)));
        }
        float tone = floor(v + b);
        if (mark + b * 0.9 > 1.0) tone = 2.0;
        half4 col = tone < 0.5 ? tone0 : (tone < 1.5 ? tone1 : tone2);
        return mix(tone0, col, amount);
    }
"""
/**
 * The Now Playing backdrop: artwork blown up and reduced to three slate tones with ordered
 * dithering, drifting slowly. With [levels] it becomes a visualizer: the picture breathes with
 * the bass, a halo around the artwork at [art] (backdrop coordinates, corner radius [artRadius])
 * follows the spectrum, and beats send rings outwards. AGSL on API 33+, a CPU-dithered bitmap
 * (which only breathes) elsewhere.
 */
@Composable
fun DitherBackdrop(
    sample: ArtSample?,
    drifting: Boolean,
    modifier: Modifier = Modifier,
    levels: VisualizerLevels? = null,
    art: () -> Rect = { Rect.Zero },
    artRadius: () -> Float = { 0f },
) {
    val colors = Slate.colors
    val intensity = LocalDither.current
    val time = rememberDriftClock(drifting && intensity > 0f && !LocalReduceMotion.current)
    val visual = Visual(levels, art, artRadius)

    Box(modifier.fillMaxSize().background(colors.bg)) {
        Crossfade(sample, animationSpec = tween(700), label = "backdrop") { current ->
            if (current == null) return@Crossfade
            val tones = remember(current, colors) { tonesFor(current, colors) }
            when {
                intensity <= 0f -> Box(Modifier.fillMaxSize().background(lerp(colors.bg, tones.tint, 0.22f)))
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
                    ShaderBackdrop(current, tones, intensity, time, visual)
                else -> BitmapBackdrop(current, tones, intensity, time, visual)
            }
        }
    }
}

/** Seconds of drift, advanced at ~20 fps: slow motion does not need more, and it saves battery. */
@Composable
private fun rememberDriftClock(running: Boolean): State<Float> {
    val time = remember { mutableFloatStateOf(11f) }
    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) {
            delay(34)
            val now = withFrameNanos { it }
            time.floatValue += ((now - last) / 1e9f).coerceAtMost(0.1f)
            last = now
        }
    }
    return time
}

private class Visual(val levels: VisualizerLevels?, val art: () -> Rect, val radius: () -> Float)

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
private fun ShaderBackdrop(sample: ArtSample, tones: Tones, intensity: Float, time: State<Float>, visual: Visual) {
    val density = LocalDensity.current
    val cell = with(density) { 2.5.dp.toPx() }.roundToInt().coerceAtLeast(2).toFloat()
    val reach = with(density) { 72.dp.toPx() }
    val shader = remember(sample) {
        RuntimeShader(BACKDROP_SHADER).apply {
            val art = BitmapShader(sample.bitmap, Shader.TileMode.MIRROR, Shader.TileMode.MIRROR)
            art.filterMode = BitmapShader.FILTER_MODE_LINEAR
            setInputShader("art", art)
            setFloatUniform("artSize", sample.bitmap.width.toFloat(), sample.bitmap.height.toFloat())
        }
    }
    Canvas(
        Modifier.fillMaxSize().drawWithCache {
            shader.setFloatUniform("resolution", size.width, size.height)
            shader.setFloatUniform("cell", cell)
            shader.setFloatUniform("amount", 0.35f + 0.65f * intensity)
            shader.setColorUniform("tone0", tones.base.toArgb())
            shader.setColorUniform("tone1", tones.mid.toArgb())
            shader.setColorUniform("tone2", tones.tint.toArgb())
            shader.setFloatUniform("reach", reach)
            val brush = ShaderBrush(shader)
            onDrawBehind {
                shader.setFloatUniform("time", time.value)
                val levels = visual.levels
                if (levels != null) {
                    levels.frame // read so each update redraws
                    val box = visual.art()
                    shader.setFloatUniform("bands", levels.bands)
                    shader.setFloatUniform("bass", levels.bass)
                    shader.setFloatUniform("energy", levels.energy)
                    shader.setFloatUniform("pulse", levels.pulse)
                    shader.setFloatUniform("beatAge", levels.beatAge.coerceAtMost(10f))
                    shader.setFloatUniform("artBox", box.center.x, box.center.y, box.width / 2f, box.height / 2f)
                    shader.setFloatUniform("artRadius", visual.radius())
                } else {
                    shader.setFloatUniform("artRadius", 0f)
                    shader.setFloatUniform("bands", silence)
                    shader.setFloatUniform("bass", 0f)
                    shader.setFloatUniform("energy", 0f)
                    shader.setFloatUniform("pulse", 0f)
                    shader.setFloatUniform("beatAge", 10f)
                    shader.setFloatUniform("artBox", 0f, 0f, 0f, 0f)
                }
                drawRect(brush)
            }
        },
    ) {}
}

private val silence = FloatArray(12)

@Composable
private fun BitmapBackdrop(sample: ArtSample, tones: Tones, intensity: Float, time: State<Float>, visual: Visual) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val cell = with(density) { 3.dp.toPx() }.roundToInt().coerceAtLeast(2)
        val columns = ceil(constraints.maxWidth / cell.toFloat()).toInt().coerceAtLeast(1)
        val rows = ceil(constraints.maxHeight / cell.toFloat()).toInt().coerceAtLeast(1)
        // Extra margin so the drift never exposes an edge.
        val margin = 12
        val bitmap by produceState<Bitmap?>(null, sample, tones, columns, rows) {
            value = withContext(Dispatchers.Default) {
                ditherBackdropBitmap(sample.bitmap, tones, columns + margin * 2, rows + margin * 2)
            }
        }
        val paint = remember { android.graphics.Paint().apply { isFilterBitmap = false } }
        val dst = remember { android.graphics.RectF() }
        Canvas(Modifier.fillMaxSize()) {
            val image = bitmap ?: return@Canvas
            val t = time.value
            val levels = visual.levels
            levels?.frame
            val swell = if (levels != null) 1f + levels.bass * 0.05f + levels.pulse * 0.025f else 1f
            // Drift in whole dither cells so the pattern stays crisp.
            val dx = (sin(t * 0.13f) * margin * 0.9f).roundToInt()
            val dy = (cos(t * 0.089f) * margin * 0.9f).roundToInt()
            val origin = Offset(((dx - margin) * cell).toFloat(), ((dy - margin) * cell).toFloat())
            val extent = Size((image.width * cell).toFloat(), (image.height * cell).toFloat())
            val grow = (swell - 1f) / 2f
            dst.set(
                origin.x - extent.width * grow,
                origin.y - extent.height * grow,
                origin.x + extent.width * (1f + grow),
                origin.y + extent.height * (1f + grow),
            )
            paint.alpha = ((0.35f + 0.65f * intensity) * 255).roundToInt()
            drawIntoCanvas { it.nativeCanvas.drawBitmap(image, null, dst, paint) }
        }
    }
}

private fun ditherBackdropBitmap(art: Bitmap, tones: Tones, width: Int, height: Int): Bitmap {
    val aw = art.width
    val ah = art.height
    val src = IntArray(aw * ah).also { art.getPixels(it, 0, aw, 0, 0, aw, ah) }
    val luma = FloatArray(src.size) {
        val c = src[it]
        (0.299f * ((c shr 16) and 255) + 0.587f * ((c shr 8) and 255) + 0.114f * (c and 255)) / 255f
    }
    fun sample(x: Float, y: Float): Float {
        val cx = x.coerceIn(0f, aw - 1.001f)
        val cy = y.coerceIn(0f, ah - 1.001f)
        val x0 = cx.toInt()
        val y0 = cy.toInt()
        val fx = cx - x0
        val fy = cy - y0
        val top = luma[y0 * aw + x0] * (1 - fx) + luma[y0 * aw + x0 + 1] * fx
        val bottom = luma[(y0 + 1) * aw + x0] * (1 - fx) + luma[(y0 + 1) * aw + x0 + 1] * fx
        return top * (1 - fy) + bottom * fy
    }
    fun smooth(a: Float, b: Float, v: Float): Float {
        val t = ((v - a) / (b - a)).coerceIn(0f, 1f)
        return t * t * (3 - 2 * t)
    }
    val cover = max(width / aw.toFloat(), height / ah.toFloat()) * 1.2f
    val palette = intArrayOf(tones.base.toArgb(), tones.mid.toArgb(), tones.tint.toArgb())
    val out = IntArray(width * height)
    for (y in 0 until height) {
        val fall = 1f - smooth(0.12f, 0.86f, y / height.toFloat())
        for (x in 0 until width) {
            val lum = smooth(0.04f, 0.82f, sample((x - width * 0.5f) / cover + aw * 0.5f, (y - height * 0.38f) / cover + ah * 0.5f))
            val v = (0.16f + lum * 0.92f) * fall * 1.75f
            out[y * width + x] = palette[(v + Bayer.threshold(x, y)).toInt().coerceIn(0, 2)]
        }
    }
    return Bitmap.createBitmap(out, width, height, Bitmap.Config.ARGB_8888)
}
