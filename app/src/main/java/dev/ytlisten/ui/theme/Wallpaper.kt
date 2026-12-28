package dev.ytlisten.ui.theme

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import dev.ytlisten.core.WallpaperStyle
import dev.ytlisten.platform.PlatformContext
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The longest side of a stored photo, and the width a preset is drawn at. */
internal const val WALLPAPER_SIZE = 480

val LocalWallpaper = compositionLocalOf<ImageBitmap?> { null }
val LocalVisualizerEnabled = compositionLocalOf { true }

/**
 * Owned by the app view model. Keep only an orientation-correct, bounded copy in private storage.
 * The picked file is needed only during import. Atomic replacement preserves the previous photo
 * if its provider goes away or the device runs out of space.
 */
class Wallpaper {
    var previewBlur by mutableStateOf<Float?>(null)
    private val lock = Mutex()
    private var loaded = false
    var source by mutableStateOf<WallpaperBitmap?>(null)
        private set
    var busy by mutableStateOf(false)
        private set

    suspend fun load(context: PlatformContext) = lock.withLock {
        if (loaded) return@withLock
        source = withContext(Dispatchers.IO) { readWallpaper(context) }
        loaded = true
    }

    /** Imports [file], or removes the photo when it is null. */
    suspend fun replace(context: PlatformContext, file: WallpaperFile?) = lock.withLock {
        busy = true
        try {
            source = withContext(Dispatchers.IO) {
                if (file == null) {
                    deleteWallpaper(context)
                    null
                } else {
                    importWallpaper(context, file)
                }
            }
            loaded = true
        } finally {
            busy = false
        }
    }
}

internal fun blurRadius(shortSide: Int, amount: Float): Int =
    if (amount <= 0f) 0 else (shortSide * 0.1f * amount.coerceAtMost(1f)).roundToInt().coerceAtLeast(1)

private val wallpaperWorker = Dispatchers.Default.limitedParallelism(1)

@Composable
fun rememberWallpaper(wallpaper: Wallpaper, style: WallpaperStyle, blur: Float): ImageBitmap? {
    val source = when (style) {
        WallpaperStyle.NONE -> null
        WallpaperStyle.PHOTO -> wallpaper.source
        else -> rememberPreset(style, WALLPAPER_SIZE)
    }
    if (source == null) return null
    val radius = blurRadius(minOf(source.width, source.height), wallpaper.previewBlur ?: blur)
    // Process each distinct radius at most once per drag step. Cancel queued work while scrubbing.
    val image by produceState<ImageBitmap?>(null, source, radius) {
        value = withContext(wallpaperWorker) {
            val sharp = previewBitmap(source)
            if (radius == 0) sharp else blurred(sharp, radius)
        }
    }
    return image
}

@Composable
fun WallpaperBackground(image: ImageBitmap, modifier: Modifier = Modifier) {
    val colors = Slate.colors
    Box(modifier.fillMaxSize()) {
        Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        Box(Modifier.fillMaxSize().background(colors.bg.copy(alpha = if (colors.isDark) 0.67f else 0.77f)))
    }
}

/** Three separable box passes approximate a Gaussian on every platform without a full-screen blur layer. */
internal fun blurred(image: ImageBitmap, radius: Int): ImageBitmap {
    val w = image.width
    val h = image.height
    val pixels = IntArray(w * h)
    image.readPixels(pixels)
    val scratch = IntArray(pixels.size)
    repeat(3) {
        blurRows(pixels, scratch, w, h, radius)
        blurRows(scratch, pixels, h, w, radius)
    }
    return imageBitmapOf(pixels, w, h)
}

/** Sliding window with clamped edges. Transpose on output so the second pass blurs columns. */
internal fun blurRows(src: IntArray, dst: IntArray, width: Int, height: Int, radius: Int) {
    val span = 2 * radius + 1
    for (y in 0 until height) {
        var red = 0
        var green = 0
        var blue = 0
        val row = y * width
        for (i in -radius..radius) {
            val pixel = src[row + i.coerceIn(0, width - 1)]
            red += (pixel ushr 16) and 255
            green += (pixel ushr 8) and 255
            blue += pixel and 255
        }
        for (x in 0 until width) {
            dst[x * height + y] = (255 shl 24) or ((red / span) shl 16) or ((green / span) shl 8) or (blue / span)
            val remove = src[row + (x - radius).coerceAtLeast(0)]
            val add = src[row + (x + radius + 1).coerceAtMost(width - 1)]
            red += ((add ushr 16) and 255) - ((remove ushr 16) and 255)
            green += ((add ushr 8) and 255) - ((remove ushr 8) and 255)
            blue += (add and 255) - (remove and 255)
        }
    }
}
