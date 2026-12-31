package dev.ytlisten.ui.theme

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.AtomicFile
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import coil3.request.CachePolicy
import coil3.size.Precision
import coil3.size.Scale
import java.io.File
import java.io.FileNotFoundException

/** What the photo picker returns. */
typealias WallpaperFile = Uri

/** A wallpaper or preset thumbnail. Draw it through [previewBitmap]. */
typealias WallpaperBitmap = Bitmap

fun previewBitmap(image: WallpaperBitmap): ImageBitmap = image.asImageBitmap()

internal fun ImageBitmap.asWallpaper(): WallpaperBitmap = asAndroidBitmap()

private fun file(context: Context) = AtomicFile(File(context.noBackupFilesDir, "wallpaper.png"))

internal fun readWallpaper(context: Context): WallpaperBitmap? = try {
    file(context).openRead().use { BitmapFactory.decodeStream(it) }
} catch (_: FileNotFoundException) {
    null
}

internal fun deleteWallpaper(context: Context) {
    val file = file(context)
    file.delete()
    check(!file.baseFile.exists())
}

internal suspend fun importWallpaper(context: Context, source: WallpaperFile): WallpaperBitmap {
    val image = loadImage(context, source) {
        size(WALLPAPER_SIZE, WALLPAPER_SIZE).scale(Scale.FIT).precision(Precision.EXACT)
        memoryCachePolicy(CachePolicy.DISABLED)
        diskCachePolicy(CachePolicy.DISABLED)
    } ?: error("Cannot decode wallpaper")
    val bitmap = image.asAndroidBitmap()
    val file = file(context)
    val output = file.startWrite()
    try {
        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
        file.finishWrite(output)
    } catch (e: Exception) {
        file.failWrite(output)
        throw e
    }
    return bitmap
}
