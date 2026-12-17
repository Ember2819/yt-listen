package dev.ytlisten.ui.theme

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.AtomicFile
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Precision
import coil3.size.Scale
import coil3.toBitmap
import dev.ytlisten.core.WallpaperStyle
import kotlin.math.roundToInt
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

val LocalWallpaper = compositionLocalOf<ImageBitmap?> { null }
val LocalVisualizerEnabled = compositionLocalOf { true }

/**
 * Owned by the app view model. Keep only an orientation-correct, bounded copy in private storage.
 * The picker grant is needed only during import. Atomic replacement preserves the previous photo
 * if a provider goes away or the device runs out of space.
 */
class Wallpaper {
    var previewBlur by mutableStateOf<Float?>(null)
    private val lock = Mutex()
    private var loaded = false
    var source by mutableStateOf<Bitmap?>(null)
        private set
    var busy by mutableStateOf(false)
        private set

    private fun file(context: Context) = AtomicFile(File(context.noBackupFilesDir, "wallpaper.png"))

    suspend fun load(context: Context) = lock.withLock {
        if (loaded) return@withLock
        source = withContext(Dispatchers.IO) {
            try {
                file(context).openRead().use { BitmapFactory.decodeStream(it) }
            } catch (_: FileNotFoundException) {
                null
            }
        }
        loaded = true
    }

    suspend fun replace(context: Context, uri: Uri?) = lock.withLock {
        busy = true
        try {
            source = withContext(Dispatchers.IO) {
                val file = file(context)
                if (uri == null) {
                    file.delete()
                    check(!file.baseFile.exists())
                    return@withContext null
                }
                val request = ImageRequest.Builder(context).data(uri)
                    .size(480, 480).scale(Scale.FIT).precision(Precision.EXACT)
                    .allowHardware(false)
                    .memoryCachePolicy(CachePolicy.DISABLED)
                    .diskCachePolicy(CachePolicy.DISABLED)
                    .build()
                val result = SingletonImageLoader.get(context).execute(request) as? SuccessResult
                    ?: error("Cannot decode wallpaper")
                val bitmap = result.image.toBitmap()
                val output = file.startWrite()
                try {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                    file.finishWrite(output)
                } catch (e: Exception) {
                    file.failWrite(output)
                    throw e
                }
                bitmap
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
        else -> rememberPreset(style, 480)
    }
    if (source == null) return null
    val radius = blurRadius(minOf(source.width, source.height), wallpaper.previewBlur ?: blur)
    // Process each distinct radius at most once per drag step. Cancel queued work while scrubbing.
    val image by produceState<ImageBitmap?>(null, source, radius) {
        value = withContext(wallpaperWorker) {
            (if (radius == 0) source else blurred(source, radius)).asImageBitmap()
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

/** Three separable box passes approximate a Gaussian on API 26+ without a full-screen blur layer. */
internal fun blurred(bitmap: Bitmap, radius: Int): Bitmap {
    val w = bitmap.width
    val h = bitmap.height
    val pixels = IntArray(w * h)
    bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
    val scratch = IntArray(pixels.size)
    repeat(3) {
        blurRows(pixels, scratch, w, h, radius)
        blurRows(scratch, pixels, h, w, radius)
    }
    return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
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
