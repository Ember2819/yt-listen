package dev.ytlisten.ui.theme

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap

/** Wraps [pixels], unpremultiplied ARGB, as an image. DesktopImages.kt declares the same names for the desktop. */
internal fun imageBitmapOf(pixels: IntArray, width: Int, height: Int): ImageBitmap =
    Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888).asImageBitmap()

/** Loads an image whose pixels can be read back, or null if it can't be fetched or decoded. */
internal suspend fun loadImage(context: Context, data: Any, configure: ImageRequest.Builder.() -> Unit): ImageBitmap? {
    val request = ImageRequest.Builder(context).data(data).allowHardware(false).apply(configure).build()
    val result = SingletonImageLoader.get(context).execute(request) as? SuccessResult ?: return null
    return result.image.toBitmap().asImageBitmap()
}
