package dev.ytlisten.core

/**
 * Chapters as YouTube defines them: a list the video carries itself or, failing that, the timestamps its uploader
 * wrote in the description ("0:00 Intro", "[1:02:03] Artist - Title", "Title (12:30)").
 */
object Chapters {
    /** Timestamps in a description only count as chapters from this many on, so a stray one or two aren't mistaken for them. */
    private const val MIN_WRITTEN = 3
    private const val MAX_TITLE = 160
    /** Written lists that begin a moment in still cover the start. */
    private const val START_SLACK_MS = 5_000L

    private val TIME = Regex("""(?<![\d:.])(?:(\d{1,2}):([0-5]\d)|(\d{1,3})):([0-5]\d)(?![\d:])""")
    private val EMPTY_BRACKETS = Regex("""\(\s*[-–—]?\s*\)|\[\s*[-–—]?\s*]""")
    private val NUMBERING = Regex("""^#?\d{1,3}[.)]\s+""")
    private const val LEADING = " \t\u00a0-–—:|•·.,)]►▶»*~"
    private const val TRAILING = " \t\u00a0-–—:|•·,([~"

    /** [listed] (the video's own chapters) if there are any, else those written in [description]. */
    fun of(listed: List<Chapter>, description: String?, durationSec: Long): List<Chapter> =
        tidy(listed, durationSec).ifEmpty { tidy(written(description.orEmpty()), durationSec) }

    /** The chapter playing at [positionMs], or -1 before the first. [chapters] are in order. */
    fun indexAt(chapters: List<Chapter>, positionMs: Long): Int = chapters.indexOfLast { it.startMs <= positionMs }

    private fun tidy(chapters: List<Chapter>, durationSec: Long): List<Chapter> = chapters
        .map { it.copy(title = it.title.trim().take(MAX_TITLE)) }
        .filter { it.title.isNotEmpty() && it.startMs >= 0 && (durationSec <= 0 || it.startMs < durationSec * 1000) }
        .sortedBy { it.startMs }
        .distinctBy { it.startMs }
        .takeIf { it.size >= 2 }
        .orEmpty()

    /** The first run of ascending timestamps in [description] that begins at the start of the video. */
    private fun written(description: String): List<Chapter> {
        val found = ArrayList<Chapter>()
        for (line in plainText(description).lineSequence()) {
            val time = TIME.find(line) ?: continue
            val title = title(line) ?: continue
            val start = millis(time)
            when {
                found.isEmpty() -> if (start <= START_SLACK_MS) found += Chapter(0, title)
                start > found.last().startMs -> found += Chapter(start, title)
                else -> break
            }
        }
        return if (found.size >= MIN_WRITTEN) found else emptyList()
    }

    private fun millis(time: MatchResult): Long {
        val (hours, minutes, longMinutes, seconds) = time.destructured
        return ((hours.toLongOrNull() ?: 0) * 3600 + minutes.ifEmpty { longMinutes }.toLong() * 60 + seconds.toLong()) * 1000
    }

    /** What's left of a line without its timestamps, their brackets and separators, and any track number. */
    private fun title(line: String): String? = line
        .replace(TIME, "")
        .replace(EMPTY_BRACKETS, "")
        .trimStart { it in LEADING }
        .replace(NUMBERING, "")
        .trimStart { it in LEADING }
        .trimEnd { it in TRAILING }
        .takeIf { t -> t.any(Char::isLetterOrDigit) }

    private val BREAK = Regex("""(?i)<br\s*/?>|</(?:p|div|li)>""")
    private val TAG = Regex("""<[^>]*>""")
    private val ENTITY = Regex("""&(?:#(\d{1,7})|#[xX]([0-9a-fA-F]{1,6})|(amp|lt|gt|quot|apos|nbsp));""")

    /** Some sources give the description as HTML. */
    private fun plainText(text: String): String {
        if (!text.contains("<br", ignoreCase = true) && !text.contains("</")) return text
        return text.replace(BREAK, "\n").replace(TAG, "").replace(ENTITY) { m ->
            val code = m.groupValues[1].toIntOrNull() ?: m.groupValues[2].toIntOrNull(16)
            when {
                code != null -> if (Character.isValidCodePoint(code)) String(Character.toChars(code)) else ""
                else -> when (m.groupValues[3]) { "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"; else -> " " }
            }
        }
    }
}
