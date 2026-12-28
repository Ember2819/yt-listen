package dev.ytlisten.playback

import dev.ytlisten.data.TrackEntity

internal const val BOOKMARK_SEEK_WINDOW_MS = 5_000L

/** Resume saved long-form audio only. Restoring a paused queue has its own independent position. */
internal const val LONG_TRACK_MS = 10 * 60_000L

internal fun resumePositionFor(e: TrackEntity): Long {
    val durMs = e.durationSec * 1000
    return if (durMs > LONG_TRACK_MS && e.lastPositionMs in BOOKMARK_SEEK_WINDOW_MS until (durMs - 15_000)) e.lastPositionMs else 0
}
