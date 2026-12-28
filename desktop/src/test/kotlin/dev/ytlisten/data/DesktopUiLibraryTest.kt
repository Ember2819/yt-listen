package dev.ytlisten.data

import dev.ytlisten.core.LibraryRepository
import dev.ytlisten.core.SortOrder
import dev.ytlisten.core.Track
import dev.ytlisten.core.VideoItem
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopUiLibraryTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun overlappingScreensShareUpdatesButUnobservedResultsAreReleased() = runBlocking {
        val engine = Engine(folder.root)
        try {
            withTimeout(15_000) {
                val starts = AtomicInteger()
                val source = object : LibraryRepository by engine.library {
                    override fun tracks(sort: SortOrder) = engine.library.tracks(sort).onStart {
                        if (sort == SortOrder.RECENTLY_ADDED) starts.incrementAndGet()
                    }
                }
                val ui = DesktopUiLibrary(source, engine.scope)
                val tracks = listOf(
                    VideoItem("testTrack01", "Wind", "Sample", null, 10, null),
                    VideoItem("testTrack02", "Rain", "Sample", null, 12, null),
                )
                ui.savePlaylist("Sounds", tracks, download = false)
                val initial = CompletableDeferred<List<Track>>()
                val recent = ui.tracks() as SharedFlow<List<Track>>
                assertEquals(0, starts.get())
                val home = launch { recent.collect { initial.complete(it) } }
                val shown = initial.await()
                assertSame(shown, ui.tracks().first())
                assertEquals(listOf("Rain", "Wind"), ui.tracks(SortOrder.TITLE).first().map { it.title })
                ui.setFavorite("testTrack01", true)
                val changed = ui.tracks().first { rows -> rows.any { it.favorite } }
                assertEquals("Wind", changed.single { it.favorite }.title)
                assertEquals(1, starts.get())
                home.cancelAndJoin()
                while (recent.replayCache.isNotEmpty()) delay(10)

                engine.library.renameTrack("testTrack01", "Gust")
                assertEquals("Gust", ui.tracks().first().single { it.favorite }.title)
                assertEquals(2, starts.get())
            }
        } finally {
            engine.shutdown()
        }
    }
}
