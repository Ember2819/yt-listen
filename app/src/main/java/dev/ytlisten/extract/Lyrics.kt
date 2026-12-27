package dev.ytlisten.extract

import dev.ytlisten.core.Lrc
import dev.ytlisten.core.LyricLine
import dev.ytlisten.core.Lyrics
import dev.ytlisten.core.LyricsRepository
import dev.ytlisten.core.NavidromeId
import dev.ytlisten.core.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.IOException
import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Lyrics with no key or account beyond the listener's own server:
 *
 * - Songs from the signed-in Navidrome server come from that server only (`getLyricsBySongId`, or the older
 *   `getLyrics` on servers without it). Nothing about them is sent anywhere else, so a song the server has no lyrics
 *   for has none here either.
 * - Everything else is looked up on LRCLIB (lrclib.net), a free, open lyrics database, by the song's title, artist and
 *   length. A YouTube upload's title and channel are first read as a song ([LyricsMatcher.query]), and LRCLIB's
 *   results are only taken when they are the same recording ([LyricsMatcher.ranked]).
 *
 * Each lookup is a network request (two at most for LRCLIB), so call it when the listener asks for lyrics, never in
 * the background for a whole queue. It returns null when the source answered but has no lyrics for the song, and throws
 * an [IOException] when it couldn't be reached or failed, so the two can be told apart. Results, misses included, are
 * kept in memory for a while; failures are not.
 */
class FreeLyricsRepository internal constructor(
    private val account: suspend () -> NavidromeAccount?,
    private val subsonic: suspend (NavidromeAccount, String, Map<String, String>) -> JsonObject,
    private val lrclib: suspend (HttpUrl) -> JsonElement,
    private val now: () -> Long = System::currentTimeMillis,
) : LyricsRepository {
    constructor(navidromeStore: NavidromeStore) : this(
        account = { navidromeStore.current() },
        subsonic = { a, method, params -> Subsonic.call(a, method, params) },
        lrclib = { url -> Http.apiClient.getJson(url.toString(), mapOf("User-Agent" to Lrclib.USER_AGENT)) },
    )

    private val cache = LyricsCache()

    override suspend fun lookup(track: Track): Lyrics? = withContext(Dispatchers.Default) {
        val songId = NavidromeId.songId(track.id)
        val server = if (songId != null) account() ?: throw IOException("Not signed in to a Navidrome server") else null
        if (server != null && !NavidromeId.matchesOrigin(track.id, server.origin)) {
            throw IOException("This song belongs to a different server account")
        }
        // The server's address is part of the key, so another server's lyrics are never shown for a song.
        val key = listOf(track.id, track.title, track.channelName, track.durationSec, server?.url, server?.user).joinToString("\u0000")
        cache.get(key, now())?.let { return@withContext it.lyrics }
        val lyrics = if (server != null && songId != null) fromServer(server, songId, track) else fromLrclib(track)
        cache.put(key, lyrics, now())
        lyrics
    }

    private suspend fun fromServer(server: NavidromeAccount, songId: String, track: Track): Lyrics? {
        try {
            return ServerLyrics.structured(subsonic(server, "getLyricsBySongId", mapOf("id" to songId)))
        } catch (e: SubsonicException) {
            if (e.code == 70) return null // the server doesn't have the song (any more)
            if (e.code != 0 && e.code != 30) throw e // 0: no such method here (an HTTP 404), 30: needs a newer API
        } catch (e: HttpStatusException) {
            if (e.code !in UNSUPPORTED) throw e
        }
        // Servers without the OpenSubsonic lyrics extension. This asks the same server, by the title and artist it
        // gave the song.
        if (track.title.isBlank()) return null
        return try {
            ServerLyrics.legacy(subsonic(server, "getLyrics", mapOf("artist" to track.channelName, "title" to track.title)))
        } catch (e: SubsonicException) {
            if (e.code == 70 || e.code == 0 || e.code == 30) null else throw e
        } catch (e: HttpStatusException) {
            if (e.code in UNSUPPORTED) null else throw e
        }
    }

    private suspend fun fromLrclib(track: Track): Lyrics? {
        val query = LyricsMatcher.query(track.title, track.channelName, track.durationSec) ?: return null
        for (url in Lrclib.searches(query)) {
            val records = Lrclib.records(lrclib(url))
            for (record in LyricsMatcher.ranked(query, records)) {
                Lrclib.lyrics(record, query.durationSec)?.let { return it }
            }
        }
        return null
    }

    private companion object {
        /** HTTP answers of a server that doesn't offer a method. */
        val UNSUPPORTED = setOf(400, 404, 405, 410, 501)
    }
}

/** The last [max] lookups. A miss is forgotten after [missTtlMs], in case the lyrics are added later. */
internal class LyricsCache(private val max: Int = 64, private val missTtlMs: Long = 15 * 60_000L) {
    class Entry(val lyrics: Lyrics?, val at: Long)

    private val entries = object : LinkedHashMap<String, Entry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > max
    }

    fun get(key: String, now: Long): Entry? = synchronized(entries) {
        val e = entries[key] ?: return null
        if (e.lyrics == null && now - e.at > missTtlMs) {
            entries.remove(key)
            return null
        }
        e
    }

    fun put(key: String, lyrics: Lyrics?, now: Long) = synchronized(entries) { entries[key] = Entry(lyrics, now) }
}

// ---- Navidrome / Subsonic ---------------------------------------------------------------------------------

internal object ServerLyrics {
    const val SOURCE = "Navidrome"
    private const val MAX_LINES = 5_000
    private const val MAX_CHARS = 200_000

    private fun JsonObject.list(key: String): List<JsonObject> = when (val v = this[key]) {
        is JsonArray -> v.mapNotNull { it.obj() }
        is JsonObject -> listOf(v)
        else -> emptyList()
    }

    /**
     * An OpenSubsonic `getLyricsBySongId` answer: synced lines from its first synced entry, shifted by its offset
     * (positive shows lines sooner) and without blank ones, as [Lrc.parse] gives them; text from its first unsynced
     * entry, or else the synced lines.
     */
    fun structured(response: JsonObject): Lyrics? {
        val entries = response.objAt("lyricsList")?.list("structuredLyrics").orEmpty()
        val synced = entries.asSequence()
            .filter { it.bool("synced") == true }
            .map { entry ->
                val offset = entry.long("offset") ?: 0
                entry.list("line").take(MAX_LINES).mapNotNull { line ->
                    val start = line.long("start") ?: return@mapNotNull null
                    LyricLine((start - offset).coerceAtLeast(0), text(line).trim()).takeIf { it.text.isNotEmpty() }
                }.sortedBy { it.timeMs }.distinct()
            }
            .firstOrNull { it.isNotEmpty() }
            .orEmpty()
        val plain = entries.asSequence()
            .filter { it.bool("synced") != true }
            .map { entry -> entry.list("line").take(MAX_LINES).joinToString("\n") { text(it) }.trim() }
            .firstOrNull { it.isNotEmpty() }
            ?: synced.plainText()
        if (synced.isEmpty() && plain == null) return null
        return Lyrics(synced = synced, plain = plain?.take(MAX_CHARS), source = SOURCE)
    }

    /** A Subsonic `getLyrics` answer, whose text some servers keep as LRC. */
    fun legacy(response: JsonObject): Lyrics? {
        val value = response.objAt("lyrics")?.str("value")?.takeIf { it.length <= MAX_CHARS } ?: return null
        val synced = Lrc.parse(value).take(MAX_LINES)
        val plain = if (synced.isNotEmpty()) synced.plainText() else value.trim().takeIf { it.isNotEmpty() }
        if (synced.isEmpty() && plain == null) return null
        return Lyrics(synced = synced, plain = plain, source = SOURCE)
    }

    private fun text(line: JsonObject): String = (line["value"] as? JsonPrimitive)
        ?.takeIf { it.isString }?.content?.trimEnd().orEmpty()
}

/** The lines' text, one per line, or null when they have none. */
internal fun List<LyricLine>.plainText(): String? = joinToString("\n") { it.text.trim() }.trim().takeIf { it.isNotEmpty() }

// ---- LRCLIB -----------------------------------------------------------------------------------------------

/** A song as LRCLIB lists it. [durationSec] is 0 or less when unknown. */
internal data class LrclibRecord(
    val id: Long,
    val trackName: String,
    val artistName: String,
    val albumName: String?,
    val durationSec: Double,
    val instrumental: Boolean,
    val plainLyrics: String?,
    val syncedLyrics: String?,
) {
    val hasLyrics: Boolean get() = !plainLyrics.isNullOrBlank() || !syncedLyrics.isNullOrBlank()
}

internal object Lrclib {
    const val SOURCE = "LRCLIB"

    /** LRCLIB asks apps to name themselves. It says which app asks, and nothing about who uses it. */
    const val USER_AGENT = "Listen (https://github.com/Ember2819/yt-listen)"

    private val SEARCH = "https://lrclib.net/api/search".toHttpUrl()

    /** Answers can list 20 songs; this keeps a few more in case that changes, and no more. */
    private const val MAX_RECORDS = 30
    private const val MAX_CHARS = 100_000

    /** Synced lines are only kept when LRCLIB's length is this close to the track's: an intro shifts every line. */
    const val SYNC_TOLERANCE_SEC = 6

    /**
     * The searches to try in order (two at most). An artist read from the title is searched with the title, then the
     * title alone in case LRCLIB credits them differently. One guessed from the channel (which might be a label or a
     * lyrics channel) is tried, then a free-text search, which also finds titles like "Artist Song" with no separator.
     */
    fun searches(q: LyricsQuery): List<HttpUrl> {
        val first = q.artist?.let { SEARCH.newBuilder().addQueryParameter("track_name", q.title).addQueryParameter("artist_name", it).build() }
        val second = if (q.artist != null && !q.artistFromChannel) {
            SEARCH.newBuilder().addQueryParameter("track_name", q.title).build()
        } else {
            SEARCH.newBuilder().addQueryParameter("q", q.title).build()
        }
        return listOfNotNull(first, second)
    }

    /** The songs of a search answer. Songs without a name or artist are left out. */
    fun records(json: JsonElement): List<LrclibRecord> =
        json.arr().orEmpty().asSequence().mapNotNull { it.obj() }.take(MAX_RECORDS).mapNotNull(::record).toList()

    fun record(o: JsonObject): LrclibRecord? {
        return LrclibRecord(
            id = o.long("id") ?: 0,
            trackName = o.str("trackName") ?: o.str("name") ?: return null,
            artistName = o.str("artistName") ?: return null,
            albumName = o.str("albumName"),
            durationSec = (o["duration"] as? JsonPrimitive)?.content?.toDoubleOrNull() ?: 0.0,
            instrumental = o.bool("instrumental") == true,
            plainLyrics = o.str("plainLyrics")?.takeIf { it.length <= MAX_CHARS },
            syncedLyrics = o.str("syncedLyrics")?.takeIf { it.length <= MAX_CHARS },
        )
    }

    /**
     * [r]'s lyrics for a track of [durationSec] (-1 when unknown): synced lines only when the lengths agree within
     * [SYNC_TOLERANCE_SEC], text either way. Null when it has neither and isn't marked instrumental.
     */
    fun lyrics(r: LrclibRecord, durationSec: Long): Lyrics? {
        val gap = LyricsMatcher.gap(durationSec, r.durationSec)
        val parsed = r.syncedLyrics?.let(Lrc::parse).orEmpty()
        val synced = if (gap == null || gap <= SYNC_TOLERANCE_SEC) parsed else emptyList()
        val plain = r.plainLyrics?.trim()?.takeIf { it.isNotEmpty() } ?: parsed.plainText()
        if (synced.isEmpty() && plain == null) return if (r.instrumental) Lyrics(instrumental = true, source = SOURCE) else null
        return Lyrics(synced = synced, plain = plain, source = SOURCE)
    }
}

// ---- Matching ---------------------------------------------------------------------------------------------

/**
 * What to look for, read from a track's title and channel. [title] is the song's title without brackets, "feat."
 * credits or "Official Video"-style notes; [artists] are the credited names, [artist] the one to search with.
 */
internal data class LyricsQuery(
    val title: String,
    val artist: String?,
    val artists: List<String>,
    val artistFromChannel: Boolean,
    val durationSec: Long,
    /** Every word of the upload's raw title and channel. */
    val sourceWords: Set<String>,
    /** Every word of the upload's raw title, brackets included ("live", "remix"…). */
    val titleWords: Set<String>,
    /** The channel without " - Topic"/VEVO, letters only: "rickastley". */
    val channelKey: String,
)

/**
 * Pure functions, no network. A LRCLIB song is only taken for a track when it is the same recording: its title is
 * the track's (both ways, so "Hello" doesn't take "Hello, Goodbye"), and it credits the track's artist, or, when the
 * artist can't be told, has the same title and runs within a couple of seconds of it with no other artist as close.
 * Among those, the best has the closest length and adds no live/remix/acoustic version the track doesn't name.
 */
internal object LyricsMatcher {
    /** Below this a song is more likely a different one than the right one. */
    const val MIN_SCORE = 60.0

    /** Words that make a recording a different version, with other words or timings. */
    private val VARIANT_WORDS = setOf(
        "live", "cover", "remix", "karaoke", "instrumental", "acoustic", "sped", "slowed", "reverb", "nightcore",
        "demo", "unplugged", "reprise", "orchestral", "chipmunk", "8d", "mashup", "parody", "rehearsal", "concert",
        "session", "sessions",
    )
    /** Album words that make every song on it a different version. */
    private val ALBUM_VARIANT_WORDS = setOf("live", "unplugged", "karaoke", "acoustic", "instrumental", "concert", "sessions")

    private val DASHES = Regex("""\s+[–—‐‑−]+\s+|\s+-{1,2}\s+|\s+[–—]|[–—]\s+""")
    private val SECTION = Regex("""\s+(?:\||｜|//|•)\s+""")
    private val BRACKETS = Regex("""\s*[(\[{【〔《][^)\]}】〕》]*[)\]}】〕》]""")
    private val QUOTED = Regex("""^(.*?)\s*["“”「『]([^"“”「」『』]+)["“”」』]\s*(.*)$""")
    private val FEATURING = Regex("""(?i)\s+(?:feat\.?|ft\.?|featuring)\s+.*$""")
    private val BRACKET_FEATURING = Regex("""(?i)[(\[](?:feat\.?|ft\.?|featuring|with)\s+([^)\]]+)[)\]]""")
    private val TRAILING_NOISE = Regex(
        """(?i)[\s:,-]*\b(?:official\s+(?:music\s+|lyrics?\s+|hd\s+)?(?:video|audio|visuali[sz]er)|(?:music|lyrics?)\s+video|""" +
            """with\s+lyrics|visuali[sz]er|lyrics?|audio|mv|m/v|hd|hq|4k|explicit)\s*$""",
    )
    private val CHANNEL_SUFFIX = Regex("""(?i)(?:\s*-\s*topic|\s*vevo|\s+official(?:\s+(?:youtube\s+)?channel)?)\s*$""")
    private val ARTIST_SPLIT = Regex("""(?i)\s*(?:,|&|\+|/|;|\s(?:x|and|vs\.?|with|feat\.?|ft\.?|featuring)\s)\s*""")
    private val COLLABORATION = Regex("""(?i)\s(?:x|vs\.?)\s|/|;""")
    private val CAMEL = Regex("""(?<=\p{Ll})(?=\p{Lu})""")
    private val MARKS = Regex("""\p{M}+""")

    private fun tokens(text: String) = TrackMatcher.tokens(text)

    /** Letters and digits only: "Rick Astley", "RickAstley" and "rick-astley" all become "rickastley". */
    private fun key(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKD).replace(MARKS, "")
        .lowercase().filter { it.isLetterOrDigit() }

    /** [text] without brackets, trailing "Official Video"-style notes and (unless [keepFeaturing]) "feat." credits. */
    private fun strip(text: String, keepFeaturing: Boolean = false): String {
        var s = text.replace(BRACKETS, " ").let { if (keepFeaturing) it else it.replace(FEATURING, "") }
        while (true) {
            val next = s.replace(TRAILING_NOISE, "").trim()
            if (next == s) break
            s = next
        }
        return s.replace(Regex("""\s+"""), " ").trim().trim('-', ':', '|', ',', ' ')
    }

    private fun names(artist: String): List<String> =
        artist.split(ARTIST_SPLIT).map { it.trim() }.filter { it.isNotEmpty() && key(it).isNotEmpty() }

    /** The channel as an artist: "Rick Astley - Topic" and "RickAstleyVEVO" are "Rick Astley". */
    fun channelArtist(channel: String): String {
        val trimmed = channel.trim()
        val bare = trimmed.replace(CHANNEL_SUFFIX, "").trim()
        return if (bare != trimmed && ' ' !in bare) bare.replace(CAMEL, " ") else bare
    }

    /** [title] and [channel] read as a song, or null when there's nothing to search for. */
    fun query(title: String, channel: String, durationSec: Long): LyricsQuery? {
        val raw = title.replace(DASHES, " - ").trim()
        val section = raw.split(SECTION).firstOrNull { strip(it).isNotEmpty() } ?: raw
        val channelName = channelArtist(channel)
        val channelKey = key(channelName)

        var artistPart: String? = null
        var titlePart: String
        val dash = section.indexOf(" - ")
        val quoted = QUOTED.matchEntire(section)
        if (dash > 0) {
            val left = section.substring(0, dash)
            val right = section.substring(dash + 3)
            val leftIsArtist = !(channelKey.isNotEmpty() && key(strip(right)) == channelKey && key(strip(left)) != channelKey)
            artistPart = if (leftIsArtist) left else right
            titlePart = if (leftIsArtist) right else left
        } else if (quoted != null && quoted.groupValues[2].isNotBlank()) {
            titlePart = quoted.groupValues[2]
            artistPart = quoted.groupValues[1].takeIf { strip(it).isNotEmpty() }
        } else {
            titlePart = section
        }
        // "Artist - Song - Live at X": the title is "Song", the rest only says which version (kept in titleWords).
        val song = strip(TrackMatcher.coreTitle(titlePart)).let { it.substringBefore(" - ").trim().ifEmpty { it } }
        if (key(song).isEmpty()) return null

        // "A ft. B - Song": A and B are both credited, A is the one to search with.
        val fromTitle = artistPart?.let { strip(it, keepFeaturing = true) }?.takeIf { key(it).isNotEmpty() }
        val artists = fromTitle?.let(::names) ?: names(channelName)
        val featured = FEATURING.find(titlePart)?.value?.let { names(it.trim().substringAfter(' ')) }.orEmpty()
        val bracketFeatured = BRACKET_FEATURING.findAll(titlePart).flatMap { names(it.groupValues[1]) }.toList()
        // "Simon & Garfunkel" is searched as written; "A ft. B" as A, and "A x B" or "A / B" as A, since LRCLIB
        // seldom writes collaborations that way.
        val searchArtist = fromTitle?.let { strip(it) }?.takeIf { key(it).isNotEmpty() && !COLLABORATION.containsMatchIn(it) }
        return LyricsQuery(
            title = song,
            artist = searchArtist ?: artists.firstOrNull(),
            artists = (artists + featured + bracketFeatured).distinctBy(::key),
            artistFromChannel = fromTitle == null,
            durationSec = durationSec,
            sourceWords = tokens(title) + tokens(channel) + tokens(channelName),
            titleWords = tokens(title),
            channelKey = channelKey,
        )
    }

    /** Seconds between the two lengths, or null when either is unknown. */
    fun gap(trackSec: Long, recordSec: Double): Long? =
        if (trackSec > 0 && recordSec > 0) abs(trackSec - recordSec.roundToLong()) else null

    private enum class Credit { NAMED, IN_UPLOAD, NONE }

    private fun sameName(a: String, b: String): Boolean {
        val ka = key(a)
        val kb = key(b)
        if (ka.isEmpty() || kb.isEmpty()) return false
        if (ka == kb) return true
        // "Beyoncé" / "Beyonce Knowles", "The Weeknd" / "Weeknd": two words in common at least, or the whole name.
        val ta = tokens(a)
        val tb = tokens(b)
        val smaller = if (ta.size <= tb.size) ta else tb
        val larger = if (ta.size <= tb.size) tb else ta
        return smaller.size >= 2 && larger.containsAll(smaller) || (smaller.isNotEmpty() && smaller == larger)
    }

    private fun credit(q: LyricsQuery, r: LrclibRecord): Credit {
        val theirs = names(r.artistName).ifEmpty { listOf(r.artistName) }
        if (theirs.any { t -> q.artists.any { sameName(it, t) } }) return Credit.NAMED
        if (theirs.any { t -> (q.channelKey.isNotEmpty() && key(t) == q.channelKey) ||
                tokens(t).let { it.isNotEmpty() && q.sourceWords.containsAll(it) } }) {
            return Credit.IN_UPLOAD
        }
        return Credit.NONE
    }

    private class Scored(val record: LrclibRecord, val score: Double, val credit: Credit, val gap: Long?)

    private fun scored(q: LyricsQuery, r: LrclibRecord): Scored? {
        if (!r.hasLyrics && !r.instrumental) return null
        val candidateCore = tokens(TrackMatcher.coreTitle(r.trackName))
        val candidateMain = tokens(TrackMatcher.mainTitle(r.trackName))
        if (candidateCore.isEmpty()) return null
        // "Rick Astley Never Gonna Give You Up" with no separator: the artist's words aren't the title's.
        val artistWords = tokens(r.artistName)
        val want = tokens(q.title).let { w -> w.filter { it !in artistWords }.toSet().ifEmpty { w } }
        if (want.isEmpty()) return null
        val forward = want.count { it in candidateCore }.toDouble() / want.size
        val back = candidateMain.count { it in q.sourceWords }.toDouble() / candidateMain.size.coerceAtLeast(1)
        if (forward < 0.75 || back < 0.75) return null
        val exact = key(q.title) == key(TrackMatcher.mainTitle(r.trackName)) ||
            key(q.title) == key(TrackMatcher.coreTitle(r.trackName)) ||
            want.size == candidateMain.size && candidateMain.containsAll(want)

        val credit = credit(q, r)
        val gap = gap(q.durationSec, r.durationSec)
        // Without the artist, only the very same title and length will do.
        if (credit == Credit.NONE && !(exact && gap != null && gap <= 2)) return null

        var score = 40 * forward + if (exact) 10.0 else 0.0
        score += when (credit) {
            Credit.NAMED -> 30.0
            Credit.IN_UPLOAD -> 20.0
            Credit.NONE -> 0.0
        }
        score += when {
            gap == null -> 0.0
            gap <= 1 -> 30.0
            gap <= 3 -> 24.0
            gap <= 6 -> 15.0
            gap <= 12 -> 5.0
            gap <= 25 -> -5.0
            gap <= 60 -> -10.0
            else -> -15.0
        }
        val theirWords = tokens(r.trackName) + tokens(r.albumName.orEmpty()).filter { it in ALBUM_VARIANT_WORDS }
        val added = theirWords.count { it in VARIANT_WORDS && it !in q.sourceWords }
        val missing = q.titleWords.count { it in VARIANT_WORDS && it !in theirWords }
        score -= 25.0 * added.coerceAtMost(2) + 12.0 * missing.coerceAtMost(2)
        if (r.instrumental && !r.hasLyrics && "instrumental" !in q.titleWords) score -= 10.0
        if (!r.syncedLyrics.isNullOrBlank()) score += 4.0
        return Scored(r, score, credit, gap)
    }

    /**
     * [records] that can be [q]'s song, best first. A song matched without its artist is dropped when another
     * artist's song of that title is as close in length: then there's no telling which it is.
     */
    fun ranked(q: LyricsQuery, records: List<LrclibRecord>): List<LrclibRecord> {
        val qualified = records.mapNotNull { scored(q, it) }.filter { it.score >= MIN_SCORE }
        return qualified.asSequence()
            .filter { s ->
                s.credit != Credit.NONE ||
                    qualified.none { o -> key(o.record.artistName) != key(s.record.artistName) && o.gap != null && o.gap <= 2 }
            }
            .sortedWith(compareByDescending<Scored> { it.score }.thenBy { it.gap ?: Long.MAX_VALUE })
            .map { it.record }
            .toList()
    }

    fun best(q: LyricsQuery, records: List<LrclibRecord>): LrclibRecord? = ranked(q, records).firstOrNull()
}
