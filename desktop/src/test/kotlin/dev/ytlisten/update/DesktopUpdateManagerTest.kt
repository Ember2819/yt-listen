package dev.ytlisten.update

import dev.ytlisten.core.Settings
import dev.ytlisten.core.SettingsRepository
import dev.ytlisten.core.UpdateState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(ExperimentalCoroutinesApi::class)
class DesktopUpdateManagerTest {
    private class FakeSettings(initial: Settings) : SettingsRepository {
        override val settings = MutableStateFlow(initial)
        override suspend fun update(transform: (Settings) -> Settings) {
            settings.value = transform(settings.value)
        }
    }

    private val requests = CopyOnWriteArrayList<String>()
    private val opened = CopyOnWriteArrayList<String>()
    private var respond: (String) -> Pair<Int, String> = { 200 to release("v1.12.0", "listen_1.12.0_amd64.deb") }

    private fun release(tag: String, vararg assets: String) =
        """{"tag_name":"$tag","html_url":"https://evil.example/","assets":[${assets.joinToString(",") {
            """{"name":"$it","browser_download_url":"https://evil.example/$it","size":42}"""
        }}]}"""

    private fun manager(
        scope: CoroutineScope,
        settings: Settings = Settings(updateRepo = "owner/repo", autoCheckUpdates = false),
        open: (String) -> Unit = { opened += it },
    ) = DesktopUpdateManager(FakeSettings(settings), scope, "1.11.0", DesktopPlatform(DesktopOs.LINUX, DesktopArch.X64), {
        OkHttpClient.Builder().addInterceptor { chain ->
            val path = chain.request().url.encodedPath
            requests += path
            val (code, body) = respond(path)
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
    }, open)

    private fun TestScope.manager(open: (String) -> Unit = { opened += it }) = manager(backgroundScope, open = open)

    @Test fun offersTheReleasePageAndOpensItWithoutDownloading() = runTest {
        val updates = manager()
        updates.check()
        val update = (updates.state.value as UpdateState.Available).update
        assertEquals("https://github.com/owner/repo/releases/tag/v1.12.0", update.htmlUrl)
        assertEquals(42L, update.apkSizeBytes)

        updates.downloadAndInstall(update.copy(htmlUrl = "https://github.com/other/repo/releases/tag/v9"))
        assertTrue(opened.isEmpty())
        updates.downloadAndInstall(update)
        assertEquals(listOf(update.htmlUrl), opened.toList())
        assertEquals(UpdateState.Available(update), updates.state.value)
        assertEquals(listOf("/repos/owner/repo/releases/latest"), requests.toList())
    }

    @Test fun aBrowserFailureLeavesTheLinkOnScreen() = runTest {
        val updates = manager { throw IOException("No browser") }
        updates.check()
        updates.downloadAndInstall((updates.state.value as UpdateState.Available).update)
        val failed = updates.state.value as UpdateState.Failed
        assertTrue(failed.message, "https://github.com/owner/repo/releases/tag/v1.12.0" in failed.message)
    }

    @Test fun phoneOnlyReleasesNeverOfferAnApk() = runTest {
        val phone = release("v1.13.0", "listen-1.13.0-x86_64.apk")
        respond = { 200 to if (it.endsWith("/latest")) phone else "[$phone]" }
        val updates = manager()
        updates.check()
        assertEquals(UpdateState.Failed("Version 1.13.0 has no build for Linux x64."), updates.state.value)

        respond = { 200 to if (it.endsWith("/latest")) phone else "[$phone,${release("v1.11.0", "listen_1.11.0_amd64.deb")}]" }
        updates.check()
        assertTrue(updates.state.value is UpdateState.UpToDate)
    }

    @Test fun quietFailuresStayHidden() = runTest {
        val updates = manager()
        respond = { 500 to "" }
        updates.check(userInitiated = false)
        assertEquals(UpdateState.Idle, updates.state.value)
        updates.check()
        assertTrue(updates.state.value is UpdateState.Failed)
    }

    @Test fun missingRepositoryAndMissingReleasesReadDifferently() = runTest {
        val updates = manager()
        respond = { 404 to "" }
        updates.check()
        assertEquals(UpdateState.Failed("Couldn't find the public repository owner/repo on GitHub."), updates.state.value)
        respond = { if (it.endsWith("/latest")) 404 to "" else 200 to "{}" }
        updates.check()
        assertEquals(UpdateState.Failed("owner/repo has no releases yet."), updates.state.value)
    }

    @Test fun automaticChecksWaitForStartupAndRespectThePreference() = runTest {
        manager()
        advanceTimeBy(48 * 3_600_000L)
        assertTrue(requests.isEmpty())

        val updates = manager(backgroundScope, Settings(updateRepo = "owner/repo"))
        runCurrent()
        advanceTimeBy(59_000)
        assertTrue(requests.isEmpty())
        advanceTimeBy(2_000)
        updates.state.first { it is UpdateState.Available }
        assertEquals(1, requests.size)
    }
}
