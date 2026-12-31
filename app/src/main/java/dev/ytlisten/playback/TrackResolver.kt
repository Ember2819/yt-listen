package dev.ytlisten.playback

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ResolvingDataSource
import dev.ytlisten.core.NavidromeId
import dev.ytlisten.data.Engine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Resolves `ytlisten://track/<id>` at load time (on ExoPlayer's loader thread): local file if downloaded,
 * otherwise a stream URL from the extractor chain. The resolution is pinned per id so that seeks within the same
 * item keep hitting the same bytes (a different format mid-item would corrupt the extractor state).
 */
@UnstableApi
class TrackResolver(private val engine: Engine) : ResolvingDataSource.Resolver {

    data class Pinned(
        val uri: Uri, val headers: Map<String, String>, val local: Boolean, val expiresAt: Long,
        val backend: String?, val isHls: Boolean = false, val sessionId: Long? = null, val isLive: Boolean = false,
    )

    private val pinned = ConcurrentHashMap<String, Pinned>()
    private val excluded = ConcurrentHashMap<String, MutableSet<String>>()
    internal val serverBuffers = ServerBufferSessions()

    override fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
        val id = MediaItems.idFromUri(dataSpec.uri) ?: return dataSpec
        val buffer = serverBuffers[dataSpec.key]
        val p = pin(id)
        val sessionId = p.sessionId
        if (sessionId != null &&
            buffer?.canLoad(sessionId) { engine.navidromeStore.sessionId } != true
        ) {
            throw IOException("The server account changed during playback")
        }
        var spec = dataSpec.withUri(p.uri)
        if (p.headers.isNotEmpty()) spec = spec.withAdditionalHeaders(p.headers)
        return spec
    }

    /** The current resolution of [id], resolving it first if there is none. Blocks: call off the main thread. */
    fun pin(id: String): Pinned {
        val sessionId = if (NavidromeId.isSong(id)) engine.navidromeStore.sessionId else null
        return pinned[id]?.takeIf {
            it.local || (it.sessionId == sessionId && it.expiresAt > System.currentTimeMillis())
        } ?: resolve(id, sessionId).also { pinned[id] = it }
    }

    private fun resolve(id: String, sessionId: Long?): Pinned = try {
        runBlocking(Dispatchers.IO) {
            val path = engine.db.tracks().get(id)?.downloadedAudioPath()
            if (path != null) {
                Pinned(Uri.fromFile(File(path)), emptyMap(), true, Long.MAX_VALUE, null)
            } else {
                val ex = excluded[id].orEmpty().toSet()
                val s = withTimeout(90_000) { engine.resolver.resolve(id, exclude = ex, useCache = ex.isEmpty()) }
                if (sessionId != null && sessionId != engine.navidromeStore.sessionId) {
                    throw IOException("The server account changed during playback")
                }
                Pinned(Uri.parse(s.url), s.headers, false, s.expiresAt, s.backend, s.isHls, sessionId, s.isLive)
            }
        }
    } catch (e: IOException) {
        throw e
    } catch (e: InterruptedException) {
        throw java.io.InterruptedIOException("Interrupted")
    } catch (e: Throwable) {
        throw IOException(e.message ?: "Couldn't resolve audio stream", e)
    }

    fun hasStaleServerBuffer(sourceKey: String?): Boolean =
        serverBuffers[sourceKey]?.isStale(engine.navidromeStore.sessionId) == true

    /** Forget the resolution for [id]; if [rejected], also skip the backend that produced the failing URL. */
    fun invalidate(id: String, rejected: Boolean) {
        val p = pinned.remove(id)
        // An address that has run its time says nothing about the backend it came from.
        if (rejected && p != null && !p.local && p.backend != null && p.expiresAt > System.currentTimeMillis()) {
            excluded.getOrPut(id) { ConcurrentHashMap.newKeySet() }.add(p.backend)
        }
        engine.resolver.invalidate(id)
    }

    fun clearExclusions(id: String) {
        excluded.remove(id)
    }

    /** Drop pins for items that are no longer current so a later replay picks up a finished download. */
    fun retainOnly(ids: Set<String>) {
        pinned.keys.retainAll(ids)
    }
}
