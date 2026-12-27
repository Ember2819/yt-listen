package dev.ytlisten.data

import java.lang.reflect.Proxy
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class RoomTrackSelectionTest {
    @Test fun emptySelectionDoesNotQueryAnd999IdsUseTheNarrowQuery() = runTest {
        val requested = List(999) { "queued-$it" }.toSet()
        val row = track(requested.last())
        val queries = mutableListOf<String>()
        val dao = trackDao { name, args ->
            queries += name
            assertEquals(requested.toList(), args?.single())
            flowOf(listOf(row))
        }

        assertEquals(emptyList<TrackEntity>(), dao.observeTrackSelection(emptySet()).single())
        assertEquals(listOf(row), dao.observeTrackSelection(requested).single())
        assertEquals(listOf("observeByIds"), queries)
    }

    @Test fun moreThan999IdsUseOneFullQueryAndKeepMatchesAcrossTheWholeSelection() = runTest {
        val requested = List(1_000) { "queued-$it" }.toSet()
        val first = track(requested.first())
        val last = track(requested.last())
        val queries = mutableListOf<String>()
        val dao = trackDao { name, _ ->
            queries += name
            flowOf(listOf(last, track("outside"), first))
        }

        assertEquals(listOf(last, first), dao.observeTrackSelection(requested).single())
        assertEquals(listOf("observeUnordered"), queries)
    }

    private fun trackDao(query: (String, Array<out Any?>?) -> Any): TrackDao = Proxy.newProxyInstance(
        TrackDao::class.java.classLoader,
        arrayOf(TrackDao::class.java),
    ) { _, method, args -> query(method.name, args) } as TrackDao

    private fun track(id: String) = TrackEntity(
        id = id,
        title = id,
        channelName = "Channel",
        channelId = null,
        durationSec = 100,
        thumbnailUrl = null,
        localThumbPath = null,
        addedAt = 0,
        downloadState = "DONE",
        progress = 1f,
        localPath = null,
        fileSizeBytes = 0,
        errorMessage = null,
        lastPlayedAt = null,
        playCount = 0,
        lastPositionMs = 0,
        favorite = false,
        sourceUsed = null,
        mimeType = null,
    )
}
