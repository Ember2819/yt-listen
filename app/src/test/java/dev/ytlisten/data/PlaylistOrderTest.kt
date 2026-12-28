package dev.ytlisten.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaylistOrderTest {
    private class FakeDao : PlaylistDao {
        val rows = ArrayList<PlaylistTrackRef>()
        override suspend fun trackIds(id: Long) = rows.filter { it.playlistId == id }.sortedBy { it.position }.map { it.trackId }
        override suspend fun refs(): List<PlaylistTrackRef> = rows
        override suspend fun insertRefs(refs: List<PlaylistTrackRef>) = refs.map { insertRef(it) }
        override suspend fun insertRef(ref: PlaylistTrackRef): Long {
            if (rows.any { it.playlistId == ref.playlistId && it.trackId == ref.trackId }) return -1
            rows += ref
            return rows.size.toLong()
        }
        override suspend fun maxPosition(id: Long) = rows.filter { it.playlistId == id }.maxOfOrNull { it.position } ?: -1
        override suspend fun deleteRef(playlistId: Long, trackId: String) {
            rows.removeAll { it.playlistId == playlistId && it.trackId == trackId }
        }
        override suspend fun clearRefs(id: Long) { rows.removeAll { it.playlistId == id } }
        override fun observePlaylists(): Flow<List<PlaylistEntity>> = error("unused")
        override fun observeRefs(): Flow<List<PlaylistTrackRef>> = error("unused")
        override suspend fun syncId(id: Long): String? = error("unused")
        override suspend fun contains(list: Long, track: String): Boolean = error("unused")
        override suspend fun containing(id: String): List<String> = error("unused")
        override suspend fun playlists(): List<PlaylistEntity> = error("unused")
        override suspend fun insert(p: PlaylistEntity): Long = error("unused")
        override suspend fun delete(id: Long) = error("unused")
        override suspend fun rename(id: Long, name: String) = error("unused")
    }

    private val dao = FakeDao()

    private fun fill() = runBlocking {
        listOf("a", "b", "c").forEach { dao.append(1, it) }
        dao.append(2, "z")
    }

    @Test fun aRemovedTrackGoesBackWhereItWas() = runBlocking {
        fill()
        for (id in listOf("a", "b", "c")) {
            val index = dao.trackIds(1).indexOf(id)
            dao.deleteRef(1, id)
            dao.insertAt(1, id, index)
            assertEquals(listOf("a", "b", "c"), dao.trackIds(1))
        }
        assertEquals(listOf("z"), dao.trackIds(2))
    }

    @Test fun insertingIsBoundedAndNeverDuplicates() = runBlocking {
        fill()
        dao.insertAt(1, "d", 99)
        dao.insertAt(1, "a", 2)
        assertEquals(listOf("a", "b", "c", "d"), dao.trackIds(1))
    }
}
