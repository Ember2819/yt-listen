package dev.ytlisten.platform

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.runInterruptible
import java.io.Closeable
import java.io.File
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.StandardWatchEventKinds.ENTRY_CREATE
import java.util.Properties
import java.util.UUID

/** The process holding the file lock is the only owner of Room, downloads and the playback queue.
 * Further launches wake it through the private data directory, without opening a listening port. */
internal class DesktopProfile private constructor(val root: File, private val lockChannel: FileChannel) : Closeable {
    private val state = File(root, "window.properties")
    private val prefs = Properties().apply {
        if (state.isFile) runCatching { state.inputStream().buffered().use { load(it) } }
    }
    val hasSavedSize = prefs.containsKey("width") && prefs.containsKey("height")
    val volume: Float get() = prefs.getProperty("volume")?.toFloatOrNull()?.takeIf { it in 0f..1f } ?: 1f
    val width: Int get() = prefs.getProperty("width")?.toIntOrNull()?.coerceIn(350, 8192) ?: 456
    val height: Int get() = prefs.getProperty("height")?.toIntOrNull()?.coerceIn(460, 8192) ?: 800
    val maximized: Boolean get() = prefs.getProperty("maximized").toBoolean()

    fun rememberSize(width: Int, height: Int) {
        prefs.setProperty("width", width.toString())
        prefs.setProperty("height", height.toString())
    }

    fun rememberMaximized(value: Boolean) {
        prefs.setProperty("maximized", value.toString())
    }

    fun save(volume: Float) {
        prefs.setProperty("volume", volume.toString())
        val temp = File(root, "window.properties.tmp")
        temp.outputStream().buffered().use { prefs.store(it, null) }
        Files.move(temp.toPath(), state.toPath(), REPLACE_EXISTING)
    }

    /** Register before draining so even a second launch during a cold start is delivered. */
    fun launches(): Flow<String> = flow {
        val inbox = File(root, "launches").apply { mkdirs() }
        FileSystems.getDefault().newWatchService().use { watcher ->
            inbox.toPath().register(watcher, ENTRY_CREATE)
            while (true) {
                inbox.listFiles().orEmpty().filter { it.extension == "request" }.sortedBy { it.lastModified() }.forEach { file ->
                    val link = runCatching {
                        if (Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) && file.length() <= MAX_REQUEST &&
                            System.currentTimeMillis() - file.lastModified() < 60_000
                        ) file.readText() else null
                    }.getOrNull()
                    if (file.delete() && link != null) emit(link)
                }
                val key = runInterruptible { watcher.take() }
                key.pollEvents()
                if (!key.reset()) break
            }
        }
    }.flowOn(Dispatchers.IO)

    override fun close() = lockChannel.close()

    companion object {
        private const val MAX_REQUEST = 16_384

        private fun FileChannel.takeOwnership() = try {
            tryLock() != null
        } catch (_: OverlappingFileLockException) {
            false
        }

        fun acquire(root: File, link: String?): DesktopProfile? {
            val channel = FileChannel.open(File(root, "listen.lock").toPath(), WRITE, CREATE)
            var owner = false
            try {
                if (!channel.takeOwnership()) {
                    val request = sendRequest(root, link)
                    // A quitting window stops collecting requests before its database closes.
                    // If it releases the lock without consuming ours, finish the launch here.
                    val started = System.nanoTime()
                    while (true) {
                        if (!request.exists()) return null
                        if (channel.takeOwnership()) {
                            if (!Files.deleteIfExists(request.toPath())) return null
                            break
                        }
                        // A slow first launch will drain the queued request when it is ready.
                        if (System.nanoTime() - started >= 3_000_000_000L) return null
                        Thread.sleep(25)
                    }
                }
                return DesktopProfile(root, channel).also { owner = true }
            } finally {
                if (!owner) channel.close()
            }
        }

        private fun sendRequest(root: File, link: String?): File {
            val inbox = File(root, "launches").apply { mkdirs() }
            val id = UUID.randomUUID().toString()
            val request = File(inbox, "$id.request")
            val temp = File(inbox, "$id.tmp")
            try {
                val bytes = link.orEmpty().toByteArray()
                temp.writeBytes(if (bytes.size <= MAX_REQUEST) bytes else byteArrayOf())
                Files.move(temp.toPath(), request.toPath(), ATOMIC_MOVE)
            } finally {
                temp.delete()
            }
            return request
        }
    }
}
