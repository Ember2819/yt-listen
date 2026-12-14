package dev.ytlisten.extract

import dev.ytlisten.core.VideoItem
import java.text.Normalizer
import kotlin.math.abs

/**
 * Picks the YouTube upload that is the same recording as a song from a music link (Spotify, SoundCloud, Pandora).
 * Pure functions, no network.
 *
 * A candidate must carry the song's main title (the part before any " - " or bracket) and most of the rest, and
 * either name one of its artists or run within a few
 * seconds of the song's length. Among those, the best has the closest length, credits the artist (ideally as
 * the uploading channel, like YouTube Music's "Artist - Topic" uploads) and adds nothing the song doesn't
 * have: a "live", "cover" or "sped up" upload only wins when the song's own title says so too.
 */
object TrackMatcher {
    /** Below this a candidate is more likely a different song than the right one. */
    const val MIN_SCORE = 50.0

    /** Words that make an upload a different version of a song, unless the song's own title has them. */
    private val VARIANT_WORDS = setOf(
        "live", "cover", "remix", "karaoke", "instrumental", "acoustic", "sped", "slowed", "reverb", "nightcore",
        "8d", "reaction", "extended", "hour", "hours", "loop", "boosted", "tutorial", "lesson", "mashup", "parody",
        "concert", "rehearsal", "demo", "chipmunk", "16d", "trailer", "teaser", "snippet", "preview",
    )

    /** Words that say nothing about which recording an upload is. */
    private val NOISE_WORDS = setOf(
        "the", "a", "an", "and", "feat", "ft", "featuring", "with", "official", "video", "audio", "music", "lyrics",
        "lyric", "visualizer", "hd", "hq", "4k", "mv", "topic", "vevo", "remaster", "remastered", "version",
    )

    private val FEATURING = Regex("""\s*[(\[][^)\]]*\b(?:feat|ft|featuring|with)\b\.?[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)
    private val EDITION_SUFFIX = Regex(
        """\s+-\s+[^-]*\b(?:remaster(?:ed)?|mono|stereo|radio edit|single version|album version)\b.*$""",
        RegexOption.IGNORE_CASE,
    )
    private val SUBTITLE = Regex("""\s+[-(\[].*$""")
    private val CHANNEL_SUFFIX = Regex("""(?i)\s*(?:-\s*topic|vevo|official)\s*$""")
    private val MARKS = Regex("""\p{M}+""")
    private val SPLIT = Regex("""[^\p{L}\p{N}]+""")

    /** The title without "(feat. …)" and " - 2011 Remaster"-style edition notes. */
    fun coreTitle(title: String): String =
        title.replace(FEATURING, "").replace(EDITION_SUFFIX, "").trim().ifEmpty { title }

    /** The title before any " - subtitle" or "(bracket)": "International Love" of "International Love - Jump Smokers Mix". */
    fun mainTitle(title: String): String = coreTitle(title).replace(SUBTITLE, "").trim().ifEmpty { coreTitle(title) }

    /** What to type into a search box to find [track]. */
    fun query(track: MusicTrack): String =
        (track.artists.take(2) + coreTitle(track.title)).joinToString(" ")

    fun tokens(text: String): Set<String> =
        Normalizer.normalize(text.replace("&", " and "), Normalizer.Form.NFKD).replace(MARKS, "")
            .lowercase()
            .split(SPLIT)
            .filter { it.isNotEmpty() && it !in NOISE_WORDS }
            .toSet()

    /** "Rick Astley", "RickAstleyVEVO" and "Rick Astley - Topic" all become "rickastley". */
    private fun compact(text: String) = tokens(text.replace(CHANNEL_SUFFIX, "")).joinToString("")

    /** How well [video] matches [track], or null when it can't be the same recording. */
    fun score(track: MusicTrack, video: VideoItem): Double? {
        if (video.isLive) return null
        val songWords = tokens(track.title)
        val core = tokens(coreTitle(track.title)).ifEmpty { songWords }
        val titleWords = tokens(video.title)
        val channelWords = tokens(video.channelName.replace(CHANNEL_SUFFIX, ""))
        val uploadWords = titleWords + channelWords

        val coverage = if (core.isEmpty()) 0.5 else core.count { it in uploadWords }.toDouble() / core.size
        if (coverage < 0.5) return null
        // A remix's or edition's words can carry the coverage alone; the main title must be there regardless.
        val main = tokens(mainTitle(track.title))
        if (main.isNotEmpty() && main.count { it in uploadWords }.toDouble() / main.size < 0.75) return null

        val artistNamed = track.artists.any { a -> tokens(a).let { it.isNotEmpty() && uploadWords.containsAll(it) } }
        val channelIsArtist = video.channelName.isNotBlank() &&
            track.artists.any { compact(it).isNotEmpty() && compact(it) == compact(video.channelName) }

        val songSec = if (track.durationMs > 0) track.durationMs / 1000 else -1
        val gap = if (songSec > 0 && video.durationSec > 0) abs(video.durationSec - songSec) else -1
        if (!artistNamed && !(gap in 0..5)) return null

        var score = 45 * coverage
        if (artistNamed) score += 20
        if (channelIsArtist) score += 15
        score += when {
            gap < 0 -> 0.0
            gap <= 2 -> 30.0
            gap <= 5 -> 22.0
            gap <= 10 -> 12.0
            gap <= 20 -> 0.0
            gap <= 60 -> -15.0
            else -> -40.0
        }
        val variants = titleWords.count { it in VARIANT_WORDS && it !in songWords }
        score -= 20.0 * variants.coerceAtMost(2)
        // Extra words beyond the song and artist (other songs in a medley, a different subtitle) cost a little.
        val artistWords = track.artists.flatMap { tokens(it) }.toSet()
        val extra = titleWords.count { it !in songWords && it !in artistWords && it !in VARIANT_WORDS }
        score -= 2.0 * extra.coerceAtMost(5)
        return score
    }

    /** The best of [candidates] for [track], if any is good enough. */
    fun best(track: MusicTrack, candidates: List<VideoItem>): VideoItem? =
        candidates.asSequence()
            .mapNotNull { v -> score(track, v)?.let { v to it } }
            .filter { it.second >= MIN_SCORE }
            .maxByOrNull { it.second }
            ?.first
}
