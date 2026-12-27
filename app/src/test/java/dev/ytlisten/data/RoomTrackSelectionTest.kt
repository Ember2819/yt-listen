package dev.ytlisten.data

import java.lang.reflect.Proxy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

        fun observe(ids: Set<String>) = dao.observeTrackSelection(
            ids,
            observeInvalidations = { error("Unexpected invalidation listener") },
            readInTransaction = { error("Unexpected transaction") },
        )

        assertEquals(emptyList<TrackEntity>(), observe(emptySet()).single())
        assertEquals(listOf(row), observe(requested).single())
        assertEquals(listOf("observeByIds"), queries)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun largeSelectionReadsBoundedBatchesInOneTransactionPerInvalidation() = runTest {
        val requested = List(1_000) { "queued-$it" }
        val missing = requested[500]
        val first = track(requested.first())
        val last = track(requested.last())
        val outside = track("outside")
        val rows = mutableMapOf(first.id to first, last.id to last, outside.id to outside)
        val queries = mutableListOf<List<*>>()
        var inTransaction = false
        var transactions = 0
        val dao = trackDao { name, args ->
            assertEquals("getAll", name)
            assertTrue(inTransaction)
            val batch = args?.first() as List<*>
            queries += batch
            batch.mapNotNull { rows[it as String] }
        }

        val invalidations = MutableSharedFlow<Set<String>>(replay = 1)
        val tracksChanged = setOf("tracks")
        assertTrue(invalidations.tryEmit(tracksChanged))
        val observed = dao.observeTrackSelection(
            requested.toSet(),
            observeInvalidations = { invalidations },
            readInTransaction = { read ->
                assertFalse(inTransaction)
                inTransaction = true
                transactions++
                try {
                    read()
                } finally {
                    inTransaction = false
                }
            },
        )
        val snapshots = mutableListOf<List<TrackEntity>>()
        val listener = backgroundScope.launch { observed.toList(snapshots) }
        runCurrent()

        val batches = listOf(requested.take(999), requested.drop(999))
        assertEquals(1, invalidations.subscriptionCount.value)
        assertEquals(1, transactions)
        assertEquals(batches, queries)
        assertEquals(listOf(first, last), snapshots.single())

        val added = track(missing)
        val updated = last.copy(progress = 0.5f, downloadState = "DOWNLOADING")
        rows[missing] = added
        rows[last.id] = updated
        assertTrue(invalidations.tryEmit(tracksChanged))
        runCurrent()

        assertEquals(2, transactions)
        assertEquals(batches + batches, queries)
        assertEquals(listOf(listOf(first, last), listOf(first, added, updated)), snapshots)

        listener.cancelAndJoin()
        assertEquals(0, invalidations.subscriptionCount.value)
        assertTrue(invalidations.tryEmit(tracksChanged))
        runCurrent()
        assertEquals(2, transactions)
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
