package dev.ytlisten.download

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.IOException

internal fun readThumbnail(file: File): ThumbnailImage? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    val sample = thumbnailSampleSize(bounds.outWidth, bounds.outHeight) ?: return null
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    val bitmap = BitmapFactory.decodeFile(file.path, options) ?: return null
    return AndroidThumbnailImage(bitmap, bounds.outWidth * 3 == bounds.outHeight * 4)
}

private class AndroidThumbnailImage(
    private val bitmap: Bitmap,
    override val sourceIsFourByThree: Boolean,
) : ThumbnailImage {
    override val width: Int get() = bitmap.width
    override val height: Int get() = bitmap.height

    override fun pixel(x: Int, y: Int): Int = bitmap.getPixel(x, y)

    override fun writeCrop(x: Int, y: Int, width: Int, height: Int, file: File) {
        val crop = Bitmap.createBitmap(bitmap, x, y, width, height)
        try {
            file.outputStream().use { output ->
                if (!crop.compress(Bitmap.CompressFormat.JPEG, 90, output)) throw IOException("Couldn't encode thumbnail")
            }
        } finally {
            if (crop !== bitmap) crop.recycle()
        }
    }

    override fun close() = bitmap.recycle()
}
