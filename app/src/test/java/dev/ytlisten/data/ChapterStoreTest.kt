package dev.ytlisten.data

import dev.ytlisten.core.Chapter
import dev.ytlisten.core.VideoItem
import dev.ytlisten.ui.common.asStreamTrack
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.io.IOException

class ChapterStoreTest {
    private val dir = File.createTempFile("listen", "chapters").apply { delete(); mkdirs() }
    private val list = listOf(Chapter(0, "One"), Chapter(60_000, "Two"))
    private var lookups = 0
    private var answer: () -> List<Chapter> = { list }

    @After fun clean() { dir.deleteRecursively() }

    private fun store() = ChapterStore({ File(dir, "$it.json") }) { lookups++; answer() }
    private fun track(local: Boolean, durationSec: Long = 3600) =
        VideoItem("dQw4w9WgXcQ", "Mix", "Someone", null, durationSec, null).asStreamTrack().copy(localPath = if (local) "/a.webm" else null)

    private suspend fun ChapterStore.found(local: Boolean) = withTimeout(5_000) { chapters(track(local)).first { it.isNotEmpty() } }
    private suspend fun ChapterStore.nothing(local: Boolean, durationSec: Long = 3600) =
        assertNull(withTimeoutOrNull(200) { chapters(track(local, durationSec)).first { it.isNotEmpty() } })

    @Test fun aStreamBringsItsOwn() = runBlocking {
        val store = store()
        store.nothing(local = false)
        store.remember("dQw4w9WgXcQ", list)
        assertEquals(list, store.found(local = false))
        assertEquals(0, lookups)
    }

    @Test fun aDownloadKeepsThem() = runBlocking {
        store().save("dQw4w9WgXcQ", list)
        assertEquals(list, store().found(local = true))
        assertEquals(0, lookups)
    }

    @Test fun anEmptyStreamResultDoesNotHideSavedChapters() = runBlocking {
        val track = track(local = true)
        store().save(track.id, list)

        val reopened = store()
        reopened.remember(track.id, emptyList())

        assertEquals(list, reopened.found(local = true))
        assertEquals(0, lookups)
    }

    @Test fun anEmptyStreamResultDoesNotClearLoadedChapters() = runBlocking {
        val track = track(local = true)
        store().save(track.id, list)
        val reopened = store()
        assertEquals(list, reopened.found(local = true))

        reopened.remember(track.id, emptyList())

        assertEquals(list, reopened.chapters(track).first())
        assertEquals(0, lookups)
    }

    @Test fun anOlderDownloadIsLookedUpOnce() = runBlocking {
        assertEquals(list, store().found(local = true))
        assertEquals(list, store().found(local = true))
        assertEquals(1, lookups)
    }

    @Test fun findingNoneIsRemembered() = runBlocking {
        answer = { emptyList() }
        store().nothing(local = true)
        store().nothing(local = true)
        assertEquals(1, lookups)
    }

    @Test fun aFailedLookupIsTriedAgain() = runBlocking {
        answer = { throw IOException("offline") }
        store().nothing(local = true)
        answer = { list }
        assertEquals(list, store().found(local = true))
    }

    @Test fun shortDownloadsAreNotLookedUp() = runBlocking {
        store().nothing(local = true, durationSec = 240)
        assertEquals(0, lookups)
    }
}
