package dev.ytlisten.download

import dev.ytlisten.platform.executable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

internal suspend fun remuxHlsAudio(input: File, output: File) = runInterruptible(Dispatchers.IO) {
    val process = try {
        ProcessBuilder(
            executable("ffmpeg"), "-nostdin", "-loglevel", "error", "-y",
            "-protocol_whitelist", "file", "-format_whitelist", "mov,aac,mpegts", "-i", input.absolutePath,
            "-map", "0:a:0", "-c:a", "copy", "-movflags", "+faststart", "-f", "mp4", output.absolutePath,
        ).redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
    } catch (e: IOException) {
        throw IOException("Couldn't start FFmpeg to save the download", e)
    }

    try {
        if (!process.waitFor(2, TimeUnit.MINUTES)) throw IOException("Saving the download with FFmpeg timed out")
        if (process.exitValue() != 0) throw IOException("Couldn't save the download as one file")
        Unit
    } finally {
        if (process.isAlive) {
            process.destroyForcibly()
            // Wait for FFmpeg to stop writing before HlsDownloader removes the staged output.
            process.waitFor()
        }
    }
}
