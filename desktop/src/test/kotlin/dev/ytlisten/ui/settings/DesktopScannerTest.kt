package dev.ytlisten.ui.settings

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopScannerTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun linuxDiscoverySortsDeviceNumbersAndHonoursExplicitSelection() {
        val entries = listOf("video10", "audio0", "video2", "video0", "video-links", "video")
        assertEquals(listOf("/dev/video0", "/dev/video2", "/dev/video10"), linuxCameraDevices(entries, null))
        assertEquals(listOf("/dev/video2"), linuxCameraDevices(entries, "/dev/video2"))
        assertEquals(emptyList<String>(), linuxCameraDevices(entries, "/tmp/unrelated"))
    }

    private val log get() = File(files.root, "nodes")
    private fun fakeCamera(): String {
        assumeTrue(File("/bin/sh").canExecute())
        val program = files.newFile("capture")
        program.writeText(
            """#!/bin/sh
            |cd "$(dirname "$0")"
            |echo "$7" >> nodes
            |case "$7" in
            | /dev/video0) exit 1 ;;
            | /dev/video1) exec sleep 60 ;;
            | /dev/video2) exec cat frame ;;
            |esac
            """.trimMargin(),
        )
        check(program.setExecutable(true))
        return program.absolutePath
    }

    private val inputs = (0..2).map { listOf("-f", "v4l2", "-i", "/dev/video$it") }

    @Test fun skipsNonCaptureAndStalledNodesThenDecodesTheFirstUsableCamera() = runBlocking {
        val executable = fakeCamera()
        val matrix = QRCodeWriter().encode("synthetic camera", BarcodeFormat.QR_CODE, 480, 480)
        files.newFile("frame").writeBytes(ByteArray(480 * 480) { if (matrix[it % 480, it / 480]) 0 else -1 })
        val result = withTimeout(5_000) {
            withContext(Dispatchers.IO) {
                scanCamera(executable, inputs, firstFrameTimeoutMs = 500) { error("Expected a readable frame") }
            }
        }
        assertEquals("synthetic camera", result)
        assertEquals(inputs.map { it.last() }, log.readLines())
    }

    @Test fun dismissingScannerStopsAStalledCaptureWithoutOpeningTheNextOne() = runBlocking {
        val executable = fakeCamera()
        val camera = async(Dispatchers.IO) {
            scanCamera(executable, inputs.drop(1), firstFrameTimeoutMs = 15_000) { error("Unexpected frame") }
        }
        withTimeout(5_000) {
            while (!log.isFile || log.length() == 0L) delay(10)
            camera.cancelAndJoin()
        }
        assertFalse(camera.isActive)
        assertEquals(listOf("/dev/video1"), log.readLines())
    }
}
