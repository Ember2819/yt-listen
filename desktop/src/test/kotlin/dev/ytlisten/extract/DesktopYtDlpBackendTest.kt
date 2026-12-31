package dev.ytlisten.extract

import dev.ytlisten.core.AudioQuality
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException

class DesktopYtDlpBackendTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun resolvesMetadataAndPassesTheSelectedQuality() = runBlocking {
        val backend = fake(
            """
            case " $* " in *" --ignore-config --no-plugin-dirs --no-playlist "*) ;; *) exit 7;; esac
            case " $* " in *" -f worstaudio[ext=webm]/worstaudio "*) ;; *) exit 8;; esac
            case " $* " in *" --skip-download "*" -- https://www.youtube.com/watch?v=$ID "*) ;; *) exit 9;; esac
            cat <<'JSON'
            {"url":"https://media.example/audio?clen=320","ext":"webm","abr":64,"protocol":"https","title":"Test","channel":"Channel","duration":90,"http_headers":{"User-Agent":"Fixture","Cookie":"private","Authorization":"private"},"chapters":[{"start_time":0,"title":"First"},{"start_time":45.5,"title":"Second"}]}
            JSON
            """,
        )
        val stream = backend.resolve(ID, AudioQuality.DATA_SAVER)
        assertEquals("Test", stream.title)
        assertEquals("audio/webm", stream.mimeType)
        assertEquals(64_000, stream.bitrate)
        assertEquals(320L, stream.contentLength)
        assertEquals(mapOf("User-Agent" to "Fixture"), stream.headers)
        assertEquals(listOf(0L, 45_500L), stream.chapters.map { it.startMs })
    }

    @Test fun successfulDownloadReportsProgressAndExposesOnlyTheFinishedFile() = runBlocking {
        val dir = folder.newFolder("audio with spaces")
        val backend = fake(
            """
            case " $* " in *" -f bestaudio[abr<=160][ext=m4a]/bestaudio[abr<=160]/bestaudio "*) ;; *) exit 7;; esac
            printf '%s\n' 'listen-progress: 12.5%' 'listen-progress: invalid' 'listen-progress:100.0%'
            printf fixture > audio.m4a
            """,
        )
        val progress = mutableListOf<Float>()
        val file = backend.download(ID, AudioQuality.BALANCED, dir, progress::add)
        assertEquals(listOf(0.125f, 1f), progress)
        assertEquals("fixture", file.readText())
        assertEquals("m4a", file.extension)
        assertEquals(listOf(file), dir.listFiles()?.toList())
    }

    @Test fun failuresNeverExposeProcessDiagnosticsOrKeepPartialFiles() = runBlocking {
        val dir = folder.newFolder()
        val backend = fake(
            """
            printf partial > audio.m4a.part
            printf 'https://server.example?password=private\n' >&2
            exit 12
            """,
        )
        val error = runCatching { backend.download(ID, AudioQuality.BEST, dir) {} }.exceptionOrNull()
        assertTrue(error is IOException)
        assertEquals("yt-dlp exited with status 12", error?.message)
        // Coroutine stack trace recovery may wrap an IOException in a copy with the same message.
        val trace = requireNotNull(error).stackTraceToString()
        assertFalse(trace.contains("server.example"))
        assertFalse(trace.contains("password=private"))
        assertEquals(emptyList<File>(), dir.listFiles()?.toList())
    }

    @Test fun timeoutsTerminateTheProcessAndItsChild() = runBlocking {
        val marker = folder.newFile()
        val backend = waitingProcess(marker, timeoutMs = 1_000)
        val error = runCatching { backend.resolve(ID, AudioQuality.BEST) }.exceptionOrNull()
        assertTrue(error is SocketTimeoutException)
        assertStopped(marker)
    }

    @Test fun cancellationTerminatesAnActiveDownloadAndClearsItsStagingDirectory() = runBlocking {
        val marker = folder.newFile()
        val dir = folder.newFolder()
        val backend = waitingProcess(marker, timeoutMs = 60_000)
        val task = async { backend.download(ID, AudioQuality.BEST, dir) {} }
        withTimeout(5_000) {
            while (marker.readLines().mapNotNull(String::toLongOrNull).size < 2) delay(10)
        }
        task.cancelAndJoin()
        assertStopped(marker)
        assertEquals(emptyList<File>(), dir.listFiles()?.toList())
    }

    @Test fun aChildHoldingStdoutCannotDelayOrOutliveAFinishedJob() = runBlocking {
        val marker = folder.newFile()
        val backend = orphaningProcess(
            marker,
            "printf '%s\\n' '{\"url\":\"https://media.example/audio\",\"ext\":\"webm\",\"abr\":64,\"protocol\":\"https\",\"title\":\"Test\",\"channel\":\"Channel\",\"duration\":90}'",
        )
        val unrelated = ProcessBuilder("sleep", "60").start()
        try {
            assertEquals("Test", backend.resolve(ID, AudioQuality.BEST).title)
            assertStopped(marker)
            assertTrue("An unrelated process was stopped", unrelated.isAlive)
        } finally {
            unrelated.destroyForcibly()
        }
        Unit
    }

    @Test fun aChildHoldingStdoutIsStoppedWhenItsParentFailsImmediately() = runBlocking {
        val marker = folder.newFile()
        val dir = folder.newFolder()
        val backend = orphaningProcess(marker, "exit 12")
        val error = runCatching { backend.download(ID, AudioQuality.BEST, dir) {} }.exceptionOrNull()
        assertEquals("yt-dlp exited with status 12", error?.message)
        assertStopped(marker)
        assertEquals(emptyList<File>(), dir.listFiles()?.toList())
    }

    /** Exits at once, leaving a child that inherited stdout. */
    private fun orphaningProcess(marker: File, finish: String): YtDlpBackend {
        // Only Linux can identify a child whose parent exited before it was sampled.
        assumeTrue(System.getProperty("os.name") == "Linux" && File("/usr/bin/setsid").canExecute() && File("/usr/bin/kill").canExecute())
        return fake(
            "sleep 60 &\nprintf '%s\\n' \"$$\" \"$!\" > \"$1\"\n$finish\n",
            5_000,
            marker.absolutePath,
        )
    }

    private fun waitingProcess(marker: File, timeoutMs: Long) = fake(
        """
        case " $* " in *" -o "*) printf partial > audio.m4a.part;; esac
        sleep 60 &
        printf '%s\n' "$$" "$!" > "$1"
        wait
        """,
        timeoutMs,
        marker.absolutePath,
    )

    private fun assertStopped(marker: File) {
        val pids = marker.readLines().map(String::toLong)
        assertEquals(2, pids.size)
        pids.forEach { assertFalse("Process $it is still running", ProcessHandle.of(it).map { handle -> handle.isAlive }.orElse(false)) }
    }

    private fun fake(script: String, timeoutMs: Long = 5_000L, vararg arguments: String): YtDlpBackend {
        assumeTrue(File("/bin/sh").canExecute())
        val file = folder.newFile().apply { writeText(script.trimIndent()) }
        return YtDlpBackend({ listOf("/bin/sh", file.absolutePath) + arguments }, timeoutMs, timeoutMs)
    }

    private companion object {
        const val ID = "AbCd1234_-0"
    }
}
