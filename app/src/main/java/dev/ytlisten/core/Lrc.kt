package dev.ytlisten.core

/**
 * Parser for standard (line-level) LRC synchronized lyrics, as served by LRCLIB and most taggers.
 *
 * Accepts `[mm:ss]`, `[mm:ss.x]`, `[mm:ss.xx]` and `[mm:ss.xxx]` timestamps — up to six minute
 * digits, so recordings longer than 99 minutes keep their later lines, and the `:` fraction
 * separator some encoders emit is tolerated too. Several timestamps on one line become one line
 * each (`[00:12.00][01:40.00] chorus` is sung twice). The `[offset:±ms]` ID tag is honoured as a
 * global correction: a positive value makes lyrics appear sooner per the usual convention
 * (Wikipedia, FFmpeg, OpenSubsonic), so the effective time is stamp − offset. Every other line
 * opener — ID tags like `[ar:]`, comments, or plain untimed text — is dropped, as are lines with no
 * visible text. Word-level `<mm:ss.xx>` tags of enhanced LRC are stripped rather than shown.
 *
 * [parse] returns the lines sorted by [LyricLine.timeMs] (a stable sort keeps same-time lines in
 * file order), with exact duplicates removed and times floored at 0. An empty result means the
 * text holds no synced lyrics; callers should fall back to plain text. [activeIndex] binary-searches
 * the sorted list, so it costs O(log n) per player tick and returns -1 before the first line.
 */
object Lrc {
    // A time tag anchored at the current position: minutes (1+ digits), seconds (1–2 digits) and an
    // optional 1–3 digit fraction separated by `.` or, from sloppy encoders, `:`.
    private val TIME_TAG = Regex("""\[(\d{1,6}):([0-5]?\d)(?:[.:](\d{1,3}))?]""")

    // Word timing of enhanced LRC, e.g. `<00:10.00>`; stripped so it never shows on screen.
    private val WORD_TAG = Regex("""<\d+:\d{1,2}(?:[.:]\d{1,3})?>""")

    // The global offset tag, e.g. `[offset:+250]` / `[ offset : -1000 ]`; whitespace tolerated.
    private val OFFSET_TAG = Regex("""\[\s*offset\s*:\s*([+-]?\d+)\s*]""", RegexOption.IGNORE_CASE)

    /** The synchronized lines of [raw], sorted by time; empty when it holds no synced lyrics. */
    fun parse(raw: String): List<LyricLine> {
        val text = raw.removePrefix("\uFEFF") // a UTF-8 BOM would otherwise block the first tag
        val offsetMs = OFFSET_TAG.find(text)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val lines = mutableListOf<LyricLine>()
        for (rawLine in text.lineSequence()) {
            val source = rawLine.trimStart()
            val times = mutableListOf<Long>()
            var cursor = 0
            while (true) {
                val match = TIME_TAG.find(source, cursor) ?: break
                if (match.range.first != cursor) break // a non-time tag comes first: metadata
                times += match.timeMs()
                cursor = match.range.last + 1
            }
            if (times.isEmpty()) continue // ID tag, comment, or plain untimed text
            val lyric = WORD_TAG.replace(source.substring(cursor), "").trim()
            if (lyric.isEmpty()) continue // instrumental gap marker with nothing to show
            times.forEach { stamp -> lines += LyricLine((stamp - offsetMs).coerceAtLeast(0L), lyric) }
        }
        return lines.sortedWith(compareBy { it.timeMs }).distinct()
    }

    /**
     * The line currently sung at [positionMs]: the last one that starts at or before it, or -1
     * before the first line. [lines] must be sorted by time, as [parse] returns them.
     */
    fun activeIndex(lines: List<LyricLine>, positionMs: Long): Int {
        var low = 0
        var high = lines.size - 1
        var active = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (lines[mid].timeMs <= positionMs) {
                active = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return active
    }

    /** All rows that start at the active timestamp, in display order. */
    internal fun activeRows(lines: List<LyricLine>, positionMs: Long): IntRange {
        val last = activeIndex(lines, positionMs)
        if (last < 0) return IntRange.EMPTY
        val startMs = lines[last].timeMs
        val first = if (startMs == Long.MIN_VALUE) 0 else activeIndex(lines, startMs - 1) + 1
        return first..last
    }

    private fun MatchResult.timeMs(): Long {
        val (minutes, seconds, fraction) = destructured
        val fractionMs = when (fraction.length) {
            0 -> 0L
            1 -> fraction.toLong() * 100
            2 -> fraction.toLong() * 10
            else -> fraction.take(3).toLong()
        }
        return minutes.toLong() * 60_000 + seconds.toLong() * 1_000 + fractionMs
    }
}
