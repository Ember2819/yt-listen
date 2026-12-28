package dev.ytlisten.extract

import dev.ytlisten.core.VideoItem
import dev.ytlisten.core.YouTubePlaylist
import dev.ytlisten.platform.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout

/** One page of a public YouTube playlist, as a backend read it. */
data class PlaylistPage(
    /** The playlist's title; only the first page needs one. */
    val name: String?,
    val items: List<VideoItem>,
    /** Entries the backend saw on this page but couldn't read: private, deleted or otherwise unplayable videos. */
    val unavailable: Int = 0,
    /** Where the next page is, or null at the end. Two cursors that are equal point at the same page. */
    val next: Any? = null,
    /** A YouTube mix: it never ends, so only its first [YouTubePlaylists.Limits.maxMixItems] songs are read. */
    val endless: Boolean = false,
)

interface PlaylistBackend : Backend {
    /** [cursor] is null for the first page, else a [PlaylistPage.next] this same backend returned for [id]. */
    suspend fun playlistPage(id: String, cursor: Any?): PlaylistPage
}

/** YouTube says the playlist is private, deleted or never existed; another source won't see it either. */
class PlaylistUnavailableException(message: String, cause: Throwable? = null) : java.io.IOException(message, cause)

/** Reads a whole public playlist page after page, in order, without trusting a backend to ever stop. */
object YouTubePlaylists {
    private const val TAG = "YouTubePlaylists"

    data class Limits(
        /** YouTube itself stops playlists at 5,000 videos. */
        val maxItems: Int = 5_000,
        val maxMixItems: Int = 100,
        val maxPages: Int = 200,
        val pageTimeoutMs: Long = 20_000,
        /** Past this, what was read so far is returned as a [YouTubePlaylist.truncated] list. */
        val budgetMs: Long = 150_000,
        /** Extra tries for a page after the first one failed. */
        val retries: Int = 1,
        val retryDelayMs: Long = 750,
        /** Pages in a row that add nothing new before the backend is taken to be going round in circles. */
        val maxIdlePages: Int = 2,
    )

    /** How YouTube shows an entry it won't play in the list: "[Private video]", "[Deleted video]", in any language. */
    private val PLACEHOLDER = Regex("^\\[[^\\[\\]]{2,60}]$")

    /**
     * [id] as backends want it: trimmed, without the "VL" YouTube's browse pages put in front.
     * @throws PlaylistUnavailableException for a personal list (Watch later, Liked videos).
     * @throws IllegalArgumentException when [id] can't be a playlist id.
     */
    fun normalizeId(id: String): String {
        val t = id.trim()
        if (YouTubeLinks.isPersonalPlaylist(t)) throw PlaylistUnavailableException("Only its owner can see that playlist")
        val bare = if (t.startsWith("VL") && YouTubeLinks.isPlaylistId(t.substring(2))) t.substring(2) else t
        require(YouTubeLinks.isPlaylistId(bare) && !YouTubeLinks.isPersonalPlaylist(bare)) { "Not a YouTube playlist: $id" }
        return bare
    }

    /** True for an entry YouTube lists but won't play, which backends still return as a "video". */
    fun isPlaceholder(v: VideoItem) = v.durationSec <= 0 && PLACEHOLDER.matches(v.title.trim())

    /**
     * Collects [first] and every page after it through [next], skipping unreadable entries and repeats.
     * A page that still fails after [Limits.retries], or the time budget, or a size limit, ends the list early
     * with [YouTubePlaylist.truncated] set; a backend that points back at a page already read, or keeps returning
     * nothing new, ends it there. Cancellation always propagates.
     */
    suspend fun collect(
        first: PlaylistPage,
        limits: Limits = Limits(),
        now: () -> Long = System::currentTimeMillis,
        onProgress: (Int) -> Unit = {},
        next: suspend (cursor: Any) -> PlaylistPage,
    ): YouTubePlaylist {
        val start = now()
        val cap = if (first.endless) minOf(limits.maxMixItems, limits.maxItems) else limits.maxItems
        val items = ArrayList<VideoItem>()
        val ids = HashSet<String>()
        var unavailable = 0
        var truncated = false

        /** True when [page] held anything not seen before (a playable video or an unavailable entry). */
        fun absorb(page: PlaylistPage): Boolean {
            var progress = page.unavailable > 0
            unavailable += page.unavailable.coerceAtLeast(0)
            for (v in page.items) {
                if (v.isLive || !YouTubeLinks.isVideoId(v.id) || isPlaceholder(v)) {
                    unavailable++
                    progress = true
                } else if (v.id !in ids) {
                    if (items.size >= cap) { truncated = true; break }
                    ids += v.id
                    items += v
                    progress = true
                }
            }
            onProgress(items.size)
            return progress
        }

        absorb(first)
        val seenCursors = HashSet<Any>()
        var cursor = first.next
        var pages = 1
        var idle = 0
        while (cursor != null && !truncated) {
            currentCoroutineContext().ensureActive()
            if (items.size >= cap || pages >= limits.maxPages || now() - start >= limits.budgetMs) {
                truncated = true
                break
            }
            if (!seenCursors.add(cursor)) {
                truncated = true
                AppLog.w(TAG, "Playlist paging looped back to a page already read; stopping at ${items.size} videos")
                break
            }
            val page = fetch(cursor, limits, next)
            if (page == null) {
                truncated = true
                break
            }
            pages++
            if (absorb(page)) {
                idle = 0
            } else if (++idle >= limits.maxIdlePages && page.next != null) {
                truncated = true
                AppLog.w(TAG, "Playlist paging stopped adding videos; stopping at ${items.size} videos")
                break
            }
            cursor = page.next
        }
        if (truncated) AppLog.i(TAG, "Playlist read in part: ${items.size} videos from $pages pages")
        val name = first.name?.trim()?.takeIf { it.isNotEmpty() } ?: "YouTube playlist"
        return YouTubePlaylist(name = name, items = items, unavailable = unavailable, truncated = truncated)
    }

    /** One page, tried again after a failure or timeout. Null when every try failed. */
    private suspend fun fetch(cursor: Any, limits: Limits, next: suspend (Any) -> PlaylistPage): PlaylistPage? {
        var attempt = 0
        while (true) {
            val failure: Throwable = try {
                return withTimeout(limits.pageTimeoutMs) { next(cursor) }
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive() // our own page timeout, not the caller giving up
                e
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e
            }
            if (attempt++ >= limits.retries) {
                AppLog.w(TAG, "Playlist page failed after ${attempt} tries: ${ErrorText.short(failure)}")
                return null
            }
            delay(limits.retryDelayMs * attempt)
        }
    }
}
