package dev.ytlisten.playback

import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import dev.ytlisten.core.NavidromeId
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong

private const val EXTRA_OCCURRENCE = "dev.ytlisten.QUEUE_OCCURRENCE"
private const val EXTRA_STREAM = "dev.ytlisten.QUEUE_STREAM"
private const val EXTRA_PLAY_NEXT = "dev.ytlisten.PLAY_NEXT"
private val nextOccurrence = AtomicLong()
private val nextServerSource = AtomicLong()

/** The last token issued in this process. Later additions of the same track get a fresh token. */
internal fun latestQueueOccurrence(): Long = nextOccurrence.get()

/** Reserve identities before looking up the rows. A slow lookup must not outlive a deletion cutoff. */
internal class QueueOccurrences(private val count: Int) {
    private val start = nextOccurrence.getAndAdd(count.toLong())

    operator fun get(index: Int): Long {
        require(index in 0 until count)
        return start + index + 1
    }
}

/** The first item carries the app's intent through Media3's normal batch transport. */
internal fun MediaItem.withQueueRequest(playNext: Boolean): MediaItem = buildUpon()
    .setRequestMetadata(
        MediaItem.RequestMetadata.Builder().setExtras(Bundle().apply { putBoolean(EXTRA_PLAY_NEXT, playNext) }).build(),
    )
    .build()

internal val MediaItem.queueRequest: Boolean?
    get() = requestMetadata.extras?.takeIf { it.containsKey(EXTRA_PLAY_NEXT) }?.getBoolean(EXTRA_PLAY_NEXT)

/** Local tag attached by the service after rebuilding the incoming items. */
internal data class QueueAddition(val playNext: Boolean, val startMs: Long)

/** Service-assigned identity for one appearance of a track, retained on move and shuffle. */
internal val MediaItem.queueOccurrence: Long
    get() = mediaMetadata.extras?.getLong(EXTRA_OCCURRENCE) ?: 0L

internal val MediaItem.isQueuedStream: Boolean
    get() = mediaMetadata.extras?.getBoolean(EXTRA_STREAM) == true

@OptIn(UnstableApi::class)
internal fun MediaItem.asNewOccurrence(stream: Boolean = false, occurrence: Long = nextOccurrence.incrementAndGet()): MediaItem {
    val extras = mediaMetadata.extras?.let(::Bundle) ?: Bundle()
    extras.putLong(EXTRA_OCCURRENCE, occurrence)
    extras.putBoolean(EXTRA_STREAM, stream)
    return buildUpon()
        .setMediaMetadata(mediaMetadata.buildUpon().setExtras(extras).build())
        .apply { if (NavidromeId.isSong(mediaId)) setCustomCacheKey(newServerSourceKey()) }
        .build()
}

@get:OptIn(UnstableApi::class)
internal val MediaItem.serverSourceKey: String?
    get() = localConfiguration?.customCacheKey?.takeIf { NavidromeId.isSong(mediaId) }

// Media3 forwards this key to each load and creates a fresh progressive source when the key changes.
private fun newServerSourceKey(): String = "navidrome:${nextServerSource.incrementAndGet()}"

@OptIn(UnstableApi::class)
internal fun MediaItem.withFreshServerSource(): MediaItem = buildUpon().setCustomCacheKey(newServerSourceKey()).build()

/**
 * Session extras and timeline updates arrive separately. Compare the occurrences visible at the
 * gesture as well as the revision. Compute this only for an edit and keep the Binder payload small.
 */
internal inline fun queueSignature(count: Int, occurrence: (Int) -> Long): ByteArray? {
    val bytes = ByteBuffer.allocate(count * Long.SIZE_BYTES)
    repeat(count) {
        val id = occurrence(it)
        if (id == 0L) return null // Controller is still displaying a speculative timeline.
        bytes.putLong(id)
    }
    return MessageDigest.getInstance("SHA-256").digest(bytes.array())
}
