package dev.ytlisten.extract

import dev.ytlisten.core.AudioQuality
import dev.ytlisten.platform.PlatformContext
import dev.ytlisten.platform.executable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.Reader
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/** Uses the host's yt-dlp installation as the last fallback. */
class YtDlpBackend internal constructor(
    private val command: () -> List<String>,
    private val resolveTimeoutMs: Long,
    private val downloadTimeoutMs: Long,
) : StreamBackend {
    constructor(@Suppress("UNUSED_PARAMETER") context: PlatformContext) :
        this({ listOf(executable("yt-dlp")) }, 110_000L, 60 * 60_000L)

    override val name = "yt-dlp"

    override suspend fun resolve(videoId: String, quality: AudioQuality): ResolvedStream {
        val url = ytDlpVideoUrl(videoId)
        val output = runYtDlp(
            listOf("-f", ytDlpFormat(quality), "--dump-json", "--skip-download", "--socket-timeout", "15", "--", url),
            resolveTimeoutMs,
        ) { it.readBoundedOutput() }
        return parseYtDlpStream(output, name)
    }

    /** Download a single format, then hand the completed file to the scheduler for its library commit. */
    suspend fun download(videoId: String, quality: AudioQuality, dir: File, onProgress: (Float) -> Unit): File {
        val url = ytDlpVideoUrl(videoId)
        var result: Path? = null
        try {
            return withContext(Dispatchers.IO) {
                val parent = dir.toPath().toAbsolutePath()
                Files.createDirectories(parent)
                val staging = Files.createTempDirectory(parent, ".yt-dlp-")
                try {
                    runYtDlp(
                        listOf(
                            "-f", ytDlpFormat(quality), "-o", "audio.%(ext)s",
                            "--no-mtime", "--socket-timeout", "20", "--retries", "5", "--http-chunk-size", "5M",
                            "--fixup", "never", "--match-filter", "!is_live",
                            "--quiet", "--progress", "--newline", "--progress-delta", "0.5",
                            "--progress-template", "download:listen-progress:%(progress._percent_str)s",
                            "--", url,
                        ),
                        downloadTimeoutMs,
                        staging.toFile(),
                    ) { it.readProgress(onProgress) }
                    val audio = staging.toFile().listFiles()?.singleOrNull { file ->
                        file.nameWithoutExtension == "audio" &&
                            file.extension !in setOf("part", "ytdl", "temp") &&
                            ytDlpAudioExtension(file.extension) != null &&
                            Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) && file.length() > 0
                    } ?: throw IOException("yt-dlp finished but produced no audio file")
                    currentCoroutineContext().ensureActive()
                    val suffix = staging.fileName.toString().removePrefix(".yt-dlp-")
                    val target = parent.resolve("$videoId.ytdlp-$suffix.${audio.extension}")
                    Files.move(audio.toPath(), target).also { result = it }.toFile()
                } finally {
                    staging.toFile().deleteRecursively()
                }
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable + Dispatchers.IO) {
                result?.let { runCatching { Files.deleteIfExists(it) } }
            }
            throw e
        }
    }

    private suspend fun <T : Any> runYtDlp(
        args: List<String>,
        timeoutMs: Long,
        directory: File? = null,
        readOutput: (Reader) -> T,
    ): T = withTimeoutOrNull(timeoutMs) {
        withContext(Dispatchers.IO) {
            // A private session also owns grandchildren left behind by a resolver that exits early.
            val prefix = if (isolatedGroup) listOf("/usr/bin/setsid", "--") else emptyList()
            val process = try {
                ProcessBuilder(prefix + command() + listOf("--ignore-config", "--no-plugin-dirs", "--no-playlist", "--no-warnings") + args)
                    .directory(directory)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start()
            } catch (_: IOException) {
                throw IOException("Couldn't start yt-dlp. Check that it is installed and executable.")
            }
            val descendants = mutableSetOf<ProcessHandle>()
            coroutineScope {
                try {
                    process.outputStream.close()
                    val output = async {
                        ProcessOutput(process) { isActive }.bufferedReader(Charsets.UTF_8).use(readOutput)
                    }
                    val exit = runInterruptible {
                        if (!isolatedGroup) {
                            // Without a separate process group, remember children while their parent is alive.
                            do {
                                process.descendants().use { children -> children.forEach { descendants.add(it) } }
                            } while (!process.waitFor(50, TimeUnit.MILLISECONDS))
                        }
                        process.waitFor()
                    }
                    if (exit != 0) throw IOException("yt-dlp exited with status $exit")
                    output.await()
                } finally {
                    stopJob(process, descendants)
                }
            }
        }
    } ?: throw SocketTimeoutException("yt-dlp timed out")

    private fun stopJob(process: Process, owned: MutableSet<ProcessHandle>) {
        if (isolatedGroup) {
            // setsid execs in the freshly spawned child. Its PID is now the private process group ID.
            // No shell, PID discovery or access to other processes' environments is involved.
            runCatching {
                val cleanup = ProcessBuilder("/usr/bin/kill", "-KILL", "--", "-${process.pid()}")
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start()
                if (!cleanup.waitFor(1, TimeUnit.SECONDS)) cleanup.destroyForcibly()
            }
        } else {
            process.descendants().use { children -> children.forEach { owned.add(it) } }
            owned.filter { it.isAlive }.forEach { it.destroyForcibly() }
        }
        if (process.isAlive) {
            process.destroyForcibly()
            process.waitFor(1, TimeUnit.SECONDS)
        }
    }

    /**
     * Ends when yt-dlp exits, even if a child still holds the pipe open. A blocking read could
     * neither notice that nor be cancelled, so wait for available bytes with a short backoff.
     */
    private class ProcessOutput(private val process: Process, private val isActive: () -> Boolean) : InputStream() {
        private val input = process.inputStream

        override fun read(): Int {
            val byte = ByteArray(1)
            return if (read(byte, 0, 1) < 0) -1 else byte[0].toInt() and 0xff
        }

        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            var pause = 2L
            while (true) {
                if (!isActive()) throw CancellationException("yt-dlp was cancelled")
                // Check for exit first. Everything yt-dlp wrote is then already in the pipe.
                val exited = !process.isAlive
                val available = input.available()
                if (available > 0) return input.read(bytes, offset, minOf(length, available))
                if (exited) return -1
                Thread.sleep(pause)
                pause = minOf(pause * 2, 50L)
            }
        }

        override fun close() = input.close()
    }

    private fun Reader.readBoundedOutput(): String {
        val output = StringBuilder()
        val buffer = CharArray(8192)
        while (true) {
            val size = read(buffer)
            if (size < 0) return output.toString()
            if (output.length + size > MAX_OUTPUT_CHARS) throw IOException("yt-dlp returned too much data")
            output.append(buffer, 0, size)
        }
    }

    private fun Reader.readProgress(onProgress: (Float) -> Unit) {
        val line = StringBuilder()
        var last = -1f
        var overflow = false
        while (true) {
            when (val char = read()) {
                -1 -> return
                '\n'.code -> {
                    if (!overflow && line.startsWith(PROGRESS_PREFIX)) {
                        val text = line.substring(PROGRESS_PREFIX.length).trim().removeSuffix("%")
                        val percent = text.toFloatOrNull()
                        if (percent != null && percent in 0f..100f && percent > last) {
                            last = percent
                            onProgress(percent / 100f)
                        }
                    }
                    line.clear()
                    overflow = false
                }
                else -> if (line.length < 128) line.append(char.toChar()) else overflow = true
            }
        }
    }

    private companion object {
        const val MAX_OUTPUT_CHARS = 16 * 1024 * 1024
        const val PROGRESS_PREFIX = "listen-progress:"

        val isolatedGroup = System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
            File("/usr/bin/setsid").canExecute() && File("/usr/bin/kill").canExecute()
    }
}
