package dev.ytlisten.playback

import android.os.Bundle
import androidx.media3.common.MediaItem
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong

private const val EXTRA_OCCURRENCE = "dev.ytlisten.QUEUE_OCCURRENCE"
private const val EXTRA_STREAM = "dev.ytlisten.QUEUE_STREAM"
private val nextOccurrence = AtomicLong()

/** Service-assigned identity for one appearance of a track, retained on move and shuffle. */
internal val MediaItem.queueOccurrence: Long
    get() = mediaMetadata.extras?.getLong(EXTRA_OCCURRENCE) ?: 0L

internal val MediaItem.isQueuedStream: Boolean
    get() = mediaMetadata.extras?.getBoolean(EXTRA_STREAM) == true

internal fun MediaItem.asNewOccurrence(stream: Boolean = false): MediaItem {
    val extras = mediaMetadata.extras?.let(::Bundle) ?: Bundle()
    extras.putLong(EXTRA_OCCURRENCE, nextOccurrence.incrementAndGet())
    extras.putBoolean(EXTRA_STREAM, stream)
    return buildUpon().setMediaMetadata(mediaMetadata.buildUpon().setExtras(extras).build()).build()
}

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
