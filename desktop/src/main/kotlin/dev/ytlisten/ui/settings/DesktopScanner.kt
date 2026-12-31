package dev.ytlisten.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import dev.ytlisten.platform.executable
import dev.ytlisten.platform.macOS
import dev.ytlisten.platform.windows
import dev.ytlisten.ui.LocalDesktopControls
import dev.ytlisten.ui.components.LoadingIndicator
import dev.ytlisten.ui.components.SheetAction
import dev.ytlisten.ui.theme.imageBitmapOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.FileDialog
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO

@Composable
internal fun rememberSyncVisibility() = LocalDesktopControls.current.syncVisibility

@Composable
internal fun ScanActions(onScan: () -> Unit, onCode: (String) -> Unit, onError: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    SheetAction(Icons.Rounded.QrCodeScanner, "Scan QR code", onScan, detail = "Use this computer’s camera.")
    SheetAction(Icons.Rounded.Image, "Open QR image", {
        chooseFile("Open a Listen QR code", FileDialog.LOAD, {}) { choice ->
            choice.onFailure { onError("Couldn’t open the image picker.") }
            val file = choice.getOrNull() ?: return@chooseFile
            scope.launch {
                val code = withContext(Dispatchers.IO) { runCatching { readQrFile(file) }.getOrNull() }
                if (code != null) onCode(code) else onError(NO_CODE)
            }
        }
    })
}

internal fun readQrFile(file: File): String? {
    require(file.isFile && file.length() in 1..32_000_000L)
    val input = ImageIO.createImageInputStream(file) ?: return null
    return input.use {
        val reader = ImageIO.getImageReaders(it).asSequence().firstOrNull() ?: return null
        try {
            reader.setInput(input, true, true)
            val sample = qrSampleSize(reader.getWidth(0), reader.getHeight(0))
            val image = reader.read(0, reader.defaultReadParam.apply { setSourceSubsampling(sample, sample, 0, 0) })
            try {
                val w = image.width
                val h = image.height
                decodeQrPixels(w, h, image.getRGB(0, 0, w, h, null, 0, w))
            } finally {
                image.flush()
            }
        } finally {
            reader.dispose()
        }
    }
}

private const val SIDE = 480

/** Camera capture exists only while this sheet is active. Frames are decoded in memory. */
@Composable
internal fun Scanner(modifier: Modifier, onCode: (String) -> Unit, onError: () -> Unit) {
    var preview by remember { mutableStateOf<ImageBitmap?>(null) }
    val foreground = rememberSyncVisibility()
    LaunchedEffect(foreground.sessionKey) {
        try {
            val code = foreground.whileVisible {
                withTimeoutOrNull(120_000) {
                    withContext(Dispatchers.IO) { scanCamera { preview = it } }
                }
            }
            if (code != null) onCode(code) else onError()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            onError()
        }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        val frame = preview
        if (frame == null) LoadingIndicator() else Image(frame, "Camera preview")
    }
}

/** Linux can expose separate capture and metadata nodes for one camera. */
internal fun linuxCameraDevices(names: List<String>, preferred: String?): List<String> {
    val node = Regex("/dev/video[0-9]+")
    if (!preferred.isNullOrBlank()) return listOf(preferred).filter(node::matches)
    return names.map { "/dev/$it" }.filter(node::matches)
        .sortedBy { it.substringAfterLast("video").toIntOrNull() ?: Int.MAX_VALUE }
}

private fun cameraInputs(ffmpeg: String): List<List<String>> = when {
    windows -> {
        val process = ProcessBuilder(ffmpeg, "-hide_banner", "-list_devices", "true", "-f", "dshow", "-i", "dummy")
            .redirectErrorStream(true).start()
        val name = try {
            check(process.waitFor(5, TimeUnit.SECONDS))
            process.inputStream.bufferedReader().useLines { lines ->
                lines.first { it.contains("(video)") }.substringAfter('"').substringBefore('"')
            }
        } finally {
            process.destroyForcibly()
        }
        listOf(listOf("-f", "dshow", "-i", "video=$name"))
    }
    macOS -> listOf(listOf("-f", "avfoundation", "-framerate", "30", "-i", "0:none"))
    else -> linuxCameraDevices(File("/dev").list().orEmpty().toList(), System.getenv("LISTEN_CAMERA"))
        .map { listOf("-f", "v4l2", "-i", it) }
}

internal suspend fun scanCamera(
    ffmpeg: String = executable("ffmpeg"),
    inputs: List<List<String>> = cameraInputs(ffmpeg),
    firstFrameTimeoutMs: Long = 5_000,
    preview: (ImageBitmap) -> Unit,
): String? {
    for (input in inputs) {
        currentCoroutineContext().ensureActive()
        try {
            return readCamera(ffmpeg, input, firstFrameTimeoutMs, preview)
        } catch (_: IOException) {
            // Busy, non-capture and unsupported device nodes typically close stdout without a frame.
            currentCoroutineContext().ensureActive()
        }
    }
    return null
}

private suspend fun readCamera(
    ffmpeg: String,
    camera: List<String>,
    firstFrameTimeoutMs: Long,
    preview: (ImageBitmap) -> Unit,
): String? = coroutineScope {
    val process = ProcessBuilder(
        listOf(ffmpeg, "-nostdin", "-loglevel", "error") + camera + listOf(
            "-an", "-vf", "fps=6,scale=$SIDE:$SIDE:force_original_aspect_ratio=increase,crop=$SIDE:$SIDE",
            "-pix_fmt", "gray", "-threads", "1", "-f", "rawvideo", "pipe:1",
        ),
    ).redirectError(ProcessBuilder.Redirect.DISCARD).start()
    val guard = launch(start = CoroutineStart.UNDISPATCHED) {
        try { awaitCancellation() } finally { process.destroyForcibly() }
    }
    // A stalled device must not consume the whole pairing window. Destroying
    // the process unblocks readFully even if the driver never emits a frame.
    val opening = launch {
        delay(firstFrameTimeoutMs)
        process.destroyForcibly()
    }
    try {
        val frame = ByteArray(SIDE * SIDE)
        val pixels = IntArray(frame.size)
        DataInputStream(process.inputStream).use { input ->
            while (true) {
                ensureActive()
                input.readFully(frame)
                if (opening.isActive) opening.cancel()
                val qr = decodeQr(PlanarYUVLuminanceSource(frame, SIDE, SIDE, 0, 0, SIDE, SIDE, false))
                if (qr != null) return@coroutineScope qr
                for (i in frame.indices) pixels[i] = (0xff shl 24) or ((frame[i].toInt() and 255) * 0x10101)
                val image = imageBitmapOf(pixels, SIDE, SIDE)
                withContext(Dispatchers.Main) { preview(image) }
            }
        }
        null
    } finally {
        opening.cancel()
        process.destroyForcibly()
        guard.cancel()
    }
}
