package dev.ytlisten.playback

import dev.ytlisten.platform.elapsedRealtime

/**
 * The stretch of a livestream that can be listened to, up to now. FFmpeg can't seek in a playlist that is still growing,
 * so [trim] has it begin with the segment that was playing [behindMs] ago, which FFmpeg then starts from.
 */
internal class DesktopLiveWindow(private val behindMs: Long) {
    /** The moment the first segment served was live, on the [elapsedRealtime] clock. Null until the playlist has been read. */
    @Volatile var startedAt: Long? = null
        private set
    /** How far the stream goes back. */
    @Volatile var lengthMs = 0L
        private set
    private var first = 0L

    /** [before] is what earlier lines said that still applies: where the decoder's setup and key are. */
    private class Segment(val lines: List<String>, val ms: Long, val before: List<String>)

    @Synchronized
    fun trim(text: String, now: Long = elapsedRealtime()): String {
        val header = mutableListOf<String>()
        val segments = mutableListOf<Segment>()
        val ending = mutableListOf<String>()
        val lasting = LinkedHashMap<String, String>()
        var before = emptyList<String>()
        var pending = mutableListOf<String>()
        var ms = 0L
        for (line in text.lineSequence().map(String::trim).filter(String::isNotEmpty)) {
            val tag = line.substringBefore(':')
            when {
                tag == "#EXT-X-ENDLIST" -> ending += line
                tag in HEADER && segments.isEmpty() -> header += line
                line.startsWith("#") -> {
                    if (tag == "#EXTINF") ms = ((line.substring(8).substringBefore(',').toDoubleOrNull() ?: 0.0) * 1000).toLong()
                    if (tag == "#EXT-X-MAP" || tag == "#EXT-X-KEY") lasting[tag] = line
                    pending += line
                }
                else -> {
                    segments += Segment(pending + line, ms, before)
                    before = lasting.values.toList()
                    pending = mutableListOf()
                }
            }
        }
        if (segments.isEmpty()) return text
        val sequence = header.firstOrNull { it.startsWith(SEQUENCE) }?.substring(SEQUENCE.length)?.trim()?.toLongOrNull() ?: 0
        lengthMs = segments.sumOf { it.ms }
        if (startedAt == null) {
            val wanted = maxOf(behindMs, MIN_BEHIND_MS)
            var kept = 0L
            var from = segments.size
            while (from > 0 && (kept < wanted || segments.size - from < MIN_SEGMENTS)) kept += segments[--from].ms
            first = sequence + from
            startedAt = now - kept
        }
        val skipped = (first - sequence).coerceIn(0, segments.size.toLong()).toInt()
        val jumps = segments.take(skipped).count { segment -> segment.lines.any { it == "#EXT-X-DISCONTINUITY" } }
        return buildString {
            for (line in header) appendLine(when {
                line.startsWith(SEQUENCE) -> "$SEQUENCE${sequence + skipped}"
                line.startsWith(JUMPS) -> "$JUMPS${(line.substring(JUMPS.length).trim().toLongOrNull() ?: 0) + jumps}"
                else -> line
            })
            if (skipped > 0) segments.getOrNull(skipped)?.before?.forEach(::appendLine)
            for (segment in segments.drop(skipped)) segment.lines.forEach(::appendLine)
            ending.forEach(::appendLine)
        }
    }

    private companion object {
        const val SEQUENCE = "#EXT-X-MEDIA-SEQUENCE:"
        const val JUMPS = "#EXT-X-DISCONTINUITY-SEQUENCE:"
        /** Enough for FFmpeg to make out the audio and to ride out a slow segment. */
        const val MIN_BEHIND_MS = 10_000L
        const val MIN_SEGMENTS = 3
        val HEADER = setOf(
            "#EXTM3U", "#EXT-X-VERSION", "#EXT-X-TARGETDURATION", "#EXT-X-MEDIA-SEQUENCE", "#EXT-X-DISCONTINUITY-SEQUENCE",
            "#EXT-X-PLAYLIST-TYPE", "#EXT-X-INDEPENDENT-SEGMENTS",
        )
    }
}
