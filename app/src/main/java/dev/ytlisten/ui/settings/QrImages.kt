package dev.ytlisten.ui.settings

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

internal const val NO_CODE = "Couldn’t read a QR code. Choose a clear picture of the code shown in Listen."

internal fun decodeQr(image: LuminanceSource): String? = try {
    QRCodeReader().decode(BinaryBitmap(HybridBinarizer(image)), mapOf(DecodeHintType.TRY_HARDER to true)).text
} catch (_: ReaderException) {
    null
}

internal fun decodeQrPixels(width: Int, height: Int, pixels: IntArray) =
    decodeQr(RGBLuminanceSource(width, height, pixels))

/** Bound decoded memory even for a full desktop screenshot. Both decoders can sample in powers of two. */
internal fun qrSampleSize(width: Int, height: Int): Int {
    require(width in 1..32768 && height in 1..32768 && width.toLong() * height <= 120_000_000L)
    var step = 1
    while (maxOf(width, height) > 2048 * step) step *= 2
    return step
}
