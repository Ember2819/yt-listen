package dev.ytlisten.tray

import java.awt.image.BufferedImage
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class StatusNotifierItemTest {
    @Test fun pixmapUsesRowMajorArgbInNetworkByteOrder() {
        val image = BufferedImage(2, 1, BufferedImage.TYPE_INT_ARGB)
        image.setRGB(0, 0, 0x81234567.toInt())
        image.setRGB(1, 0, 0x10FEDCBA)
        val pixmap = image.toTrayPixmap()
        assertEquals(2, pixmap.width)
        assertEquals(1, pixmap.height)
        assertArrayEquals(
            byteArrayOf(0x81.toByte(), 0x23, 0x45, 0x67, 0x10, 0xFE.toByte(), 0xDC.toByte(), 0xBA.toByte()),
            pixmap.argb,
        )
    }
}
