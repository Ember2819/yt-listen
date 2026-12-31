package dev.ytlisten.extract

import dev.ytlisten.core.AudioQuality
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class DesktopExtractorPreferencesTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun navidromeSessionsShareTheAccountAndReleaseTheFileOnClose() = runBlocking {
        withTimeout(5_000) {
            val root = folder.newFolder()
            val first = NavidromeStore(root)
            val second = NavidromeStore(root.resolve("."))
            val old = NavidromeAccount("http://localhost:4533/music%20", "alice", "salt", "old-token")
            val new = old.copy(user = "bob", token = "new-token")
            try {
                first.save(old)
                assertEquals(old, second.current())
                val flushing = CompletableDeferred<Unit>()
                val resume = CompletableDeferred<Unit>()
                val unsubscribe = first.sessions.beforeChange {
                    flushing.complete(Unit)
                    resume.await()
                }
                val switch = async { second.save(new) }
                flushing.await()
                val load = async(start = CoroutineStart.UNDISPATCHED) { first.current() }
                assertFalse(load.isCompleted)
                resume.complete(Unit)
                switch.await()
                unsubscribe()
                assertEquals(new, load.await())
                assertEquals(first.sessionId, second.sessionId)
                closeExtractorPreferences(root)

                val reopened = NavidromeStore(root)
                assertEquals(new, reopened.current())
                assertEquals(0L, reopened.sessionId)
                reopened.save(null)
                closeExtractorPreferences(root)
                assertNull(NavidromeStore(root).current())
            } finally {
                closeExtractorPreferences(root)
            }
        }
    }

    @Test fun oldAccountCannotReturnAStreamAfterAnotherStoreChangesTheSession() = runBlocking {
        withTimeout(5_000) {
            val root = folder.newFolder()
            try {
                val store = NavidromeStore(root)
                val old = NavidromeAccount("http://localhost:4533", "alice", "salt", "token")
                store.save(old)
                val requested = CompletableDeferred<Unit>()
                val respond = CompletableDeferred<Unit>()
                val backend = NavidromeBackend(store::forSong, { store.sessionId }) { _, _, _ ->
                    requested.complete(Unit)
                    respond.await()
                    Http.json.parseToJsonElement("""{"song":{"title":"Fixture","suffix":"mp3"}}""").obj()!!
                }
                val result = async {
                    runCatching { backend.resolve(old.localSongId("song")!!, AudioQuality.BEST) }.exceptionOrNull()
                }
                requested.await()
                NavidromeStore(root).save(old.copy(user = "bob"))
                respond.complete(Unit)
                assertTrue(result.await() is IOException)
            } finally {
                closeExtractorPreferences(root)
            }
        }
    }

    @Test fun preferredAndLiveInstancesSurviveClosingTheStore() = runBlocking {
        withTimeout(5_000) {
            val root = folder.newFolder()
            val first = "https://first.example"
            val second = "https://second.example"
            val live = "https://live.example"
            val override = "https://custom.example"
            val builtIns = listOf(first, second)
            try {
                val pool = InstancePool(root, "piped", builtIns) { listOf("$live/") }
                assertEquals(second, pool.withInstance("$override/") { base ->
                    if (base != second) throw IOException("fixture unavailable")
                    "ready"
                }.second)
                while (live !in pool.ordered(null)) delay(10)
                closeExtractorPreferences(root)

                val reopened = InstancePool(root, "piped", builtIns, liveListFetcher = null)
                assertEquals(listOf(override, second, first, live), reopened.ordered(override))
                reopened.reportFailure(second)
                closeExtractorPreferences(root)
                assertEquals(listOf(first, second, live), InstancePool(root, "piped", builtIns, null).ordered(null))
            } finally {
                closeExtractorPreferences(root)
            }
        }
    }
}
