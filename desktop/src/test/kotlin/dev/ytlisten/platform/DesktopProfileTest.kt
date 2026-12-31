package dev.ytlisten.platform

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopProfileTest {
    @get:Rule val folder = TemporaryFolder()

    private suspend fun awaitRequest(dir: File) = withTimeout(5_000) {
        while (File(dir, "launches").listFiles().orEmpty().none { it.extension == "request" }) delay(10)
    }

    @Test fun oneOwnerPerProfileDeliversColdStartLaunchAndSavesGeometry() = runBlocking {
        val dir = folder.newFolder()
        val link = "https://youtu.be/testTrack01"
        checkNotNull(DesktopProfile.acquire(dir, null)).use { profile ->
            val launch = async(Dispatchers.IO) { DesktopProfile.acquire(dir, link) }
            awaitRequest(dir)
            assertEquals(link, withTimeout(5_000) { profile.launches().first() })
            assertNull(launch.await())
            assertTrue(File(dir, "launches").listFiles().orEmpty().isEmpty())
            profile.rememberSize(533, 680)
            profile.rememberMaximized(true)
            profile.save(0.64f)
        }
        checkNotNull(DesktopProfile.acquire(dir, null)).use { profile ->
            assertEquals(533, profile.width)
            assertEquals(680, profile.height)
            assertTrue(profile.maximized)
            assertEquals(0.64f, profile.volume, 0.001f)
        }
    }

    @Test fun relaunchDuringShutdownTakesOverWithoutLeavingADuplicateRequest() = runBlocking {
        val dir = folder.newFolder()
        val first = checkNotNull(DesktopProfile.acquire(dir, null))
        val launch = async(Dispatchers.IO) { DesktopProfile.acquire(dir, "https://youtu.be/testTrack01") }
        first.use {
            awaitRequest(dir)
            it.save(0.8f)
        }
        checkNotNull(launch.await()).use { next ->
            assertEquals(0.8f, next.volume, 0f)
            assertTrue(File(dir, "launches").listFiles().orEmpty().isEmpty())
        }
    }

    @Test fun invalidPreferencesCannotPropagateNonFiniteVolumeOrDimensions() {
        val dir = folder.newFolder()
        File(dir, "window.properties").writeText("width=-8\nheight=9999999\nvolume=NaN\n")
        checkNotNull(DesktopProfile.acquire(dir, null)).use { profile ->
            assertEquals(350, profile.width)
            assertEquals(8192, profile.height)
            assertEquals(1f, profile.volume, 0f)
        }
    }
}
