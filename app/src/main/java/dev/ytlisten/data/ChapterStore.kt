package dev.ytlisten.data

import dev.ytlisten.platform.AppLog
import dev.ytlisten.core.Chapter
import dev.ytlisten.core.ChaptersRepository
import dev.ytlisten.core.NavidromeId
import dev.ytlisten.core.Track
import dev.ytlisten.extract.Http
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File

/**
 * Chapters come along with a track's stream, so one that's streaming needs no extra request ([remember]). Downloads
 * keep theirs in a small file next to the audio ([save]). A long download from before there were chapters is looked up
 * once, the first time it's played with a connection.
 */
class ChapterStore(
    private val file: (id: String) -> File,
    private val lookup: suspend (id: String) -> List<Chapter>,
) : ChaptersRepository {
    @Serializable
    private data class Stored(val startMs: Long, val title: String)

    private val known = MutableStateFlow<Map<String, List<Chapter>>>(emptyMap())

    override fun chapters(track: Track): Flow<List<Chapter>> = channelFlow {
        launch { load(track) }
        known.map { it[track.id].orEmpty() }.distinctUntilChanged().collect { send(it) }
    }

    /** Keeps chapters found in a stream. A source can omit chapters that a download already has. */
    fun remember(id: String, chapters: List<Chapter>) {
        if (chapters.isNotEmpty()) cache(id, chapters)
    }

    private fun cache(id: String, chapters: List<Chapter>) = known.update { map ->
        val room = if (map.size >= MAX_KNOWN) map.entries.drop(MAX_KNOWN / 4).associate { it.toPair() } else map
        room + (id to chapters)
    }

    /** Keeps [chapters], none included, with the downloaded track. */
    suspend fun save(id: String, chapters: List<Chapter>) {
        withContext(Dispatchers.IO) {
            runCatching {
                val target = file(id)
                target.parentFile?.mkdirs()
                target.writeText(Http.json.encodeToString(FORMAT, chapters.map { Stored(it.startMs, it.title) }))
            }.onFailure { AppLog.w(TAG, "Couldn't keep chapters: ${it.message}") }
        }
        // Last, as whoever was waiting for them may stop listening (and cancel this) once they're there.
        cache(id, chapters)
    }

    private suspend fun load(track: Track) {
        val id = track.id
        if (id in known.value || NavidromeId.isSong(id)) return
        val saved = withContext(Dispatchers.IO) {
            runCatching { Http.json.decodeFromString(FORMAT, file(id).readText()).map { Chapter(it.startMs, it.title) } }.getOrNull()
        }
        if (saved != null) return cache(id, saved)
        // A track that isn't downloaded brings its chapters with the stream.
        if (track.localPath == null || track.durationSec < MIN_LOOKUP_SEC) return
        try {
            save(id, lookup(id))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.i(TAG, "No chapters for now: ${e.message}")
        }
    }

    private companion object {
        const val TAG = "Chapters"
        const val MAX_KNOWN = 400
        const val MIN_LOOKUP_SEC = 10 * 60L
        val FORMAT = ListSerializer(Stored.serializer())
    }
}
