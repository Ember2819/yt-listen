package dev.ytlisten.download

import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import javax.imageio.stream.MemoryCacheImageOutputStream

internal fun readThumbnail(file: File): ThumbnailImage? {
    val input = ImageIO.createImageInputStream(file) ?: return null
    input.use {
        val reader = ImageIO.getImageReaders(input).asSequence().firstOrNull() ?: return null
        try {
            reader.setInput(input, true, true)
            val width = reader.getWidth(0)
            val height = reader.getHeight(0)
            val sample = thumbnailSampleSize(width, height) ?: return null
            val params = reader.defaultReadParam.apply { setSourceSubsampling(sample, sample, 0, 0) }
            return DesktopThumbnailImage(reader.read(0, params), width * 3 == height * 4)
        } finally {
            reader.dispose()
        }
    }
}

private class DesktopThumbnailImage(
    private val image: BufferedImage,
    override val sourceIsFourByThree: Boolean,
) : ThumbnailImage {
    override val width: Int get() = image.width
    override val height: Int get() = image.height

    override fun pixel(x: Int, y: Int): Int = image.getRGB(x, y)

    override fun writeCrop(x: Int, y: Int, width: Int, height: Int, file: File) {
        val crop = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val graphics = crop.createGraphics()
        try {
            graphics.drawImage(image.getSubimage(x, y, width, height), 0, 0, Color.BLACK, null)
        } finally {
            graphics.dispose()
        }
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        try {
            MemoryCacheImageOutputStream(file.outputStream()).use { output ->
                writer.output = output
                val params = writer.defaultWriteParam.apply {
                    compressionMode = ImageWriteParam.MODE_EXPLICIT
                    compressionQuality = 0.90f
                }
                writer.write(null, IIOImage(crop, null, null), params)
            }
        } finally {
            writer.dispose()
            crop.flush()
        }
    }

    override fun close() = image.flush()
}
