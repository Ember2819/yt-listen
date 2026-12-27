package dev.ytlisten.extract

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.ytlisten.core.AlbumSort
import dev.ytlisten.core.AudioQuality
import dev.ytlisten.core.MIX_SIZE
import dev.ytlisten.core.NavidromeId
import dev.ytlisten.core.NavidromeRepository
import dev.ytlisten.core.NavidromeServer
import dev.ytlisten.core.ServerAlbum
import dev.ytlisten.core.ServerArtist
import dev.ytlisten.core.ServerCollection
import dev.ytlisten.core.ServerMix
import dev.ytlisten.core.ServerPlaylist
import dev.ytlisten.core.ServerSearchResults
import dev.ytlisten.core.VideoItem
import dev.ytlisten.core.sequenceMix
import dev.ytlisten.data.safe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * A signed-in Navidrome (Subsonic) account. Requests are signed with `t = md5(password + salt)` and `s = salt`, so the
 * password itself is never kept. Servers that can't check tokens (LDAP or reverse-proxy sign-in) get the password
 * hex-encoded as `p=enc:…` instead, which Subsonic defines for them: then [salt] is empty and [token] is that value.
 */
data class NavidromeAccount(
    val url: String,
    val user: String,
    val salt: String,
    val token: String,
    internal val legacyOwner: String? = null,
    internal val legacySongs: Set<String> = emptySet(),
) {
    val server: NavidromeServer
        get() = NavidromeServer(url, user, url.toHttpUrlOrNull()?.host ?: url)

    /** The song ID namespace for this server address and username across sign-ins. */
    internal val origin: String by lazy { requireNotNull(originFor(url, user)) { "Not a server address" } }

    /** Older libraries used the raw server ID. Only their original account may reuse those rows. */
    internal fun acceptsSong(id: String): Boolean =
        NavidromeId.matchesOrigin(id, origin) && ('~' in id || (legacyOwner == origin && id in legacySongs))

    /** A missing link needs a different remedy from a link to another account. */
    internal fun requireSong(id: String) {
        if (NavidromeId.isLegacy(id) && legacyOwner == null) {
            throw IOException("Use Link server account in the song menu to link this older track.")
        }
        if (!acceptsSong(id)) throw IOException("Connect to the original server account and retry.")
    }

    internal fun localSongId(raw: String): String? {
        val old = NavidromeId.of(raw) ?: return null
        return if (old in legacySongs && acceptsSong(old)) old else NavidromeId.of(raw, origin)
    }

    /** `<url>/rest/<method>` with the sign-in and [params]. */
    fun endpoint(method: String, params: Map<String, String> = emptyMap()): HttpUrl {
        val base = requireNotNull("$url/rest/$method".toHttpUrlOrNull()) { "Not a server address: $url" }
        return base.newBuilder().apply {
            addQueryParameter("u", user)
            if (salt.isEmpty()) {
                addQueryParameter("p", token)
            } else {
                addQueryParameter("t", token)
                addQueryParameter("s", salt)
            }
            addQueryParameter("v", Subsonic.API_VERSION)
            addQueryParameter("c", Subsonic.CLIENT)
            addQueryParameter("f", "json")
            params.forEach { (k, v) -> addQueryParameter(k, v) }
        }.build()
    }

    fun coverUrl(coverArt: String?, size: Int = 600): String? =
        coverArt?.takeIf { it.isNotBlank() }?.let { endpoint("getCoverArt", mapOf("id" to it, "size" to "$size")).toString() }

    companion object {
        private fun originFor(url: String, user: String): String? {
            val base = Subsonic.normalizeUrl(url) ?: return null
            return MessageDigest.getInstance("SHA-256").digest("$base\u0000$user".toByteArray()).copyOf(16).hex()
        }

        /** Older rows stored a signed cover URL. Retain only its account identity during migration. */
        internal fun originFromCover(value: String): String? {
            val cover = value.toHttpUrlOrNull() ?: return null
            val endpoint = "/rest/getCoverArt"
            if (!cover.encodedPath.endsWith(endpoint)) return null
            val username = cover.queryParameterValues("u").singleOrNull()?.takeIf { it.isNotBlank() } ?: return null
            val base = cover.newBuilder().query(null).fragment(null).build().toString().removeSuffix(endpoint)
            return originFor(base, username)
        }

        /** An account signed with a fresh salt. */
        fun withToken(url: String, user: String, password: String, salt: String = ByteArray(8).also(SecureRandom()::nextBytes).hex()) =
            NavidromeAccount(url, user, salt, md5(password + salt))

        /** An account for servers that only take the password (Subsonic error 41). */
        fun withPassword(url: String, user: String, password: String) =
            NavidromeAccount(url, user, "", "enc:" + password.toByteArray().hex())

        private fun md5(s: String) = MessageDigest.getInstance("MD5").digest(s.toByteArray()).hex()
        private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
    }
}

/** An error the server answered with: [code] is Subsonic's (40 wrong sign-in, 41 no token sign-in, 70 not found…). */
class SubsonicException(val code: Int, message: String) : IOException(message)

object Subsonic {
    const val API_VERSION = "1.16.1"
    const val CLIENT = "Listen"

    /**
     * Turns what a listener types into the server's base address: adds a scheme (http for local addresses, https
     * otherwise), and drops a trailing slash, `/rest` or the web player's `/app/#/…`, which people tend to paste.
     * Returns null when it isn't an address.
     */
    fun normalizeUrl(input: String): String? {
        var s = input.trim().substringBefore('#').trimEnd('/')
        // The old sign-in store decoded %20 in path segments. OkHttp restores the encoding and
        // still rejects spaces in the host.
        if (s.isEmpty()) return null
        if (!s.contains("://")) s = (if (isLocal(s.substringBefore('/').substringBefore(':'))) "http://" else "https://") + s
        val url = s.toHttpUrlOrNull() ?: return null
        val segments = url.pathSegments
        var end = segments.size
        while (end > 0) {
            when (segments[end - 1]) {
                "", "app", "rest" -> end--
                else -> break
            }
        }
        // Keep encoded separators and intermediate empty segments in the server's base path.
        val path = url.encodedPathSegments.take(end).joinToString("/", prefix = "/")
        return HttpUrl.Builder().scheme(url.scheme).host(url.host).port(url.port).encodedPath(path).build().toString().trimEnd('/')
    }

    private fun isLocal(host: String): Boolean {
        val h = host.lowercase()
        if (h == "localhost" || h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".home.arpa") || '.' !in h) return true
        val parts = h.split('.').mapNotNull { it.toIntOrNull() }
        if (parts.size != 4) return false
        return parts[0] == 10 || parts[0] == 127 || (parts[0] == 192 && parts[1] == 168) ||
            (parts[0] == 172 && parts[1] in 16..31) || (parts[0] == 100 && parts[1] in 64..127) // the last: Tailscale
    }

    /** The `subsonic-response` of a call, or a [SubsonicException] when the server reports a failure. */
    suspend fun call(account: NavidromeAccount, method: String, params: Map<String, String> = emptyMap()): JsonObject {
        return request(account.endpoint(method, params))
    }

    internal fun newPlaylistUrl(account: NavidromeAccount, name: String, songIds: List<String>): HttpUrl {
        require(name.isNotBlank() && songIds.size in 1..MIX_SIZE)
        val url = account.endpoint("createPlaylist", mapOf("name" to name.trim())).newBuilder()
        for (id in songIds) {
            val songId = requireNotNull(NavidromeId.songId(id)) { "Not a Navidrome song: $id" }
            require(account.acceptsSong(id)) { "The mix contains a song from a different server account" }
            url.addQueryParameter("songId", songId)
        }
        return url.build()
    }

    // A lost response to a write must not cause a second playlist to be created.
    private val writeClient by lazy { Http.client.newBuilder().retryOnConnectionFailure(false).build() }

    internal suspend fun request(url: HttpUrl, write: Boolean = false): JsonObject {
        val root = try {
            (if (write) writeClient else Http.client).getJson(url.toString())
        } catch (e: HttpStatusException) {
            throw when (e.code) {
                401, 403 -> SubsonicException(40, "The server refused the sign-in")
                404 -> SubsonicException(0, "No Navidrome or Subsonic server at that address")
                else -> e
            }
        } catch (e: IOException) {
            if (e.message == "Invalid JSON response") throw SubsonicException(0, "No Navidrome or Subsonic server at that address")
            throw e
        }
        val response = root.obj()?.objAt("subsonic-response") ?: throw SubsonicException(0, "No Navidrome or Subsonic server at that address")
        if (response.str("status") != "ok") {
            val error = response.objAt("error")
            val code = error?.long("code")?.toInt() ?: 0
            throw SubsonicException(code, friendly(code, error?.str("message")))
        }
        return response
    }

    private fun friendly(code: Int, message: String?) = when (code) {
        40 -> "Wrong username or password"
        41 -> "The server doesn't accept token sign-in"
        50 -> "This account isn't allowed to do that"
        70 -> "The server doesn't have that any more"
        else -> message ?: "The server reported an error ($code)"
    }

    // ---- parsing ----------------------------------------------------------------------------

    private fun JsonObject.list(key: String): List<JsonObject> = when (val v = this[key]) {
        is JsonArray -> v.mapNotNull { it.obj() }
        is JsonObject -> listOf(v) // some servers send a lone item as an object
        else -> emptyList()
    }

    fun song(o: JsonObject, account: NavidromeAccount): VideoItem? {
        val id = o.str("id")?.let(account::localSongId) ?: return null
        if (o.bool("isVideo") == true) return null
        return VideoItem(
            id = id,
            title = o.str("title") ?: o.str("name") ?: return null,
            channelName = o.str("artist") ?: o.str("displayArtist") ?: o.str("album") ?: "Unknown artist",
            channelId = null,
            durationSec = o.long("duration") ?: -1,
            thumbnailUrl = account.coverUrl(o.str("coverArt") ?: o.str("albumId")),
        )
    }

    fun songs(parent: JsonObject?, key: String, account: NavidromeAccount): List<VideoItem> =
        parent?.list(key).orEmpty().mapNotNull { song(it, account) }

    fun album(o: JsonObject, account: NavidromeAccount): ServerAlbum? {
        return ServerAlbum(
            id = o.str("id") ?: return null,
            name = o.str("name") ?: o.str("title") ?: o.str("album") ?: return null,
            artist = o.str("artist") ?: o.str("displayArtist") ?: "",
            artistId = o.str("artistId"),
            year = o.long("year")?.toInt()?.takeIf { it > 0 },
            songCount = o.long("songCount")?.toInt() ?: 0,
            durationSec = o.long("duration") ?: 0,
            coverUrl = account.coverUrl(o.str("coverArt") ?: o.str("id"), 400),
        )
    }

    fun albums(parent: JsonObject?, key: String, account: NavidromeAccount) = parent?.list(key).orEmpty().mapNotNull { album(it, account) }

    fun artist(o: JsonObject, account: NavidromeAccount): ServerArtist? {
        return ServerArtist(
            id = o.str("id") ?: return null,
            name = o.str("name") ?: return null,
            albumCount = o.long("albumCount")?.toInt() ?: 0,
            coverUrl = o.str("artistImageUrl") ?: account.coverUrl(o.str("coverArt") ?: o.str("id"), 300),
        )
    }

    fun artists(parent: JsonObject?, key: String, account: NavidromeAccount) = parent?.list(key).orEmpty().mapNotNull { artist(it, account) }

    fun playlist(o: JsonObject, account: NavidromeAccount): ServerPlaylist? {
        return ServerPlaylist(
            id = o.str("id") ?: return null,
            name = o.str("name") ?: return null,
            songCount = o.long("songCount")?.toInt() ?: 0,
            durationSec = o.long("duration") ?: 0,
            coverUrl = account.coverUrl(o.str("coverArt"), 400),
            owner = o.str("owner"),
        )
    }

    fun playlists(parent: JsonObject?, key: String, account: NavidromeAccount) = parent?.list(key).orEmpty().mapNotNull { playlist(it, account) }

    fun indexedArtists(response: JsonObject, account: NavidromeAccount): List<ServerArtist> =
        response.objAt("artists")?.list("index").orEmpty().flatMap { artists(it, "artist", account) }
}

private val Context.navidromeStore: DataStore<Preferences> by preferencesDataStore(
    name = "navidrome",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/** Keeps the sign-in in its own file, which backups leave out (see `res/xml/backup_rules.xml`). */
class NavidromeStore(
    context: Context,
    private val legacySongIds: suspend (String) -> List<String> = { emptyList() },
    private val legacyOrigin: suspend (String) -> String? = { null },
) {
    private val store = context.applicationContext.navidromeStore
    // Signed stream URLs are only valid within the sign-in that created them, even on the same host.
    private val revision = MutableStateFlow(0L)
    internal val sessionId: Long get() = revision.value
    internal val sessionIds = revision.asStateFlow()

    private object K {
        val url = stringPreferencesKey("url")
        val user = stringPreferencesKey("user")
        val salt = stringPreferencesKey("salt")
        val token = stringPreferencesKey("token")
    }

    private fun read(p: Preferences): NavidromeAccount? {
        val url = p.safe(K.url)?.let(Subsonic::normalizeUrl) ?: return null
        val user = p.safe(K.user) ?: return null
        val token = p.safe(K.token) ?: return null
        return NavidromeAccount(url, user, p.safe(K.salt).orEmpty(), token)
    }

    val account: Flow<NavidromeAccount?> = store.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map(::read)
        .distinctUntilChanged()

    suspend fun current(): NavidromeAccount? = account.first()

    /** Only unscoped IDs require a database read. Never assume all older songs share one account. */
    internal suspend fun forSong(id: String): NavidromeAccount? {
        val account = current() ?: return null
        if (!NavidromeId.isLegacy(id)) return account
        val owner = legacyOrigin(id)
        return account.copy(legacyOwner = owner, legacySongs = setOf(id))
    }

    /** Look up the current account's older IDs once per browse request. */
    internal suspend fun forBrowsing(): NavidromeAccount? {
        val current = current() ?: return null
        val old = legacySongIds(current.origin)
        return if (old.isEmpty()) current else current.copy(legacyOwner = current.origin, legacySongs = old.toHashSet())
    }

    suspend fun save(account: NavidromeAccount?) {
        store.edit { p ->
            p.clear()
            if (account != null) {
                p[K.url] = account.url
                p[K.user] = account.user
                p[K.salt] = account.salt
                p[K.token] = account.token
            }
        }
        revision.update { it + 1 }
    }
}

/**
 * Streams [NavidromeId] songs from the signed-in server. Best and Balanced play the file as the server keeps it (FLAC
 * included, which ExoPlayer plays); Data saver asks the server to transcode to 128 kbps MP3.
 */
class NavidromeBackend internal constructor(
    private val currentAccount: suspend (String) -> NavidromeAccount?,
    private val currentSession: () -> Long,
    private val subsonic: suspend (NavidromeAccount, String, Map<String, String>) -> JsonObject,
) : StreamBackend {
    constructor(store: NavidromeStore) : this(store::forSong, { store.sessionId }, Subsonic::call)

    override val name = "Navidrome"
    internal val sessionId get() = currentSession()

    override suspend fun resolve(videoId: String, quality: AudioQuality): ResolvedStream {
        val songId = requireNotNull(NavidromeId.songId(videoId)) { "Not a Navidrome song: $videoId" }
        val session = sessionId
        val account = currentAccount(videoId) ?: throw IOException("Not signed in to a Navidrome server")
        account.requireSong(videoId)
        val song = subsonic(account, "getSong", mapOf("id" to songId)).objAt("song")
            ?: throw SubsonicException(70, "The server doesn't have that song any more")
        if (session != sessionId) throw IOException("The server account changed during playback")
        val transcode = quality == AudioQuality.DATA_SAVER
        val params = if (transcode) mapOf("id" to songId, "format" to "mp3", "maxBitRate" to "128") else mapOf("id" to songId, "format" to "raw")
        val suffix = song.str("suffix")?.lowercase()?.takeIf { it.matches(Regex("[a-z0-9]{1,5}")) }
        val mime = song.str("contentType") ?: "audio/mpeg"
        return ResolvedStream(
            url = account.endpoint("stream", params).toString(),
            mimeType = if (transcode) "audio/mpeg" else mime,
            ext = if (transcode) "mp3" else suffix ?: AudioPicker.extForMime(mime, "mp3"),
            bitrate = if (transcode) 128_000 else (song.long("bitRate")?.toInt() ?: 0) * 1000,
            contentLength = if (transcode) -1 else song.long("size") ?: -1,
            headers = emptyMap(),
            source = "$name · ${account.server.name}",
            backend = name,
            title = song.str("title"),
            channelName = song.str("artist"),
            durationSec = song.long("duration") ?: -1,
            thumbnailUrl = account.coverUrl(song.str("coverArt") ?: song.str("albumId")),
            // Signed with the account rather than by time; kept short so a sign-out or new server takes effect soon.
            lifetimeMs = 30 * 60_000L,
        )
    }

    /** Tells the server a song was played, so its play counts and "recently played" stay right. Best effort. */
    suspend fun scrobble(videoId: String) {
        val songId = NavidromeId.songId(videoId) ?: return
        val account = currentAccount(videoId) ?: return
        if (!account.acceptsSong(videoId)) return
        runCatching { subsonic(account, "scrobble", mapOf("id" to songId, "submission" to "true")) }
    }
}

class SubsonicNavidromeRepository(private val store: NavidromeStore) : NavidromeRepository {
    override val server: Flow<NavidromeServer?> = store.account.map { it?.server }.distinctUntilChanged()

    private suspend fun account() = store.forBrowsing() ?: throw IOException("Not signed in to a Navidrome server")

    override suspend fun connect(url: String, user: String, password: String): NavidromeServer {
        val base = Subsonic.normalizeUrl(url) ?: throw IOException("That isn't a server address")
        val name = user.trim()
        if (name.isEmpty()) throw IOException("Enter your username")
        var account = NavidromeAccount.withToken(base, name, password)
        try {
            Subsonic.call(account, "ping")
        } catch (e: SubsonicException) {
            if (e.code != 41) throw e
            account = NavidromeAccount.withPassword(base, name, password)
            Subsonic.call(account, "ping")
        }
        store.save(account)
        return account.server
    }

    override suspend fun disconnect() = store.save(null)

    override suspend fun albums(sort: AlbumSort, offset: Int, size: Int) = albums(account(), sort, offset, size)

    private suspend fun albums(a: NavidromeAccount, sort: AlbumSort, offset: Int, size: Int): List<ServerAlbum> {
        val r = Subsonic.call(a, "getAlbumList2", mapOf("type" to sort.api, "size" to "$size", "offset" to "$offset"))
        return Subsonic.albums(r.objAt("albumList2"), "album", a)
    }

    override suspend fun artists(): List<ServerArtist> {
        val a = account()
        return Subsonic.indexedArtists(Subsonic.call(a, "getArtists"), a)
    }

    override suspend fun playlists(): List<ServerPlaylist> {
        val a = account()
        return Subsonic.playlists(Subsonic.call(a, "getPlaylists").objAt("playlists"), "playlist", a)
    }

    override suspend fun album(id: String) = album(account(), id)

    private suspend fun album(a: NavidromeAccount, id: String): ServerCollection {
        val o = Subsonic.call(a, "getAlbum", mapOf("id" to id)).objAt("album") ?: throw SubsonicException(70, "Album not found")
        val album = Subsonic.album(o, a)
        val subtitle = listOfNotNull(album?.artist?.takeIf { it.isNotBlank() }, album?.year?.toString()).joinToString("  ·  ")
        return ServerCollection(album?.name ?: "Album", subtitle, a.coverUrl(o.str("coverArt") ?: id), Subsonic.songs(o, "song", a))
    }

    override suspend fun artist(id: String): ServerCollection {
        val a = account()
        val o = Subsonic.call(a, "getArtist", mapOf("id" to id)).objAt("artist") ?: throw SubsonicException(70, "Artist not found")
        val albums = Subsonic.albums(o, "album", a).sortedByDescending { it.year ?: 0 }
        // Their songs, album by album, newest first (capped, so a huge discography stays one quick load).
        val songs = coroutineScope {
            albums.take(MAX_ARTIST_ALBUMS).map { entry -> async { runCatching { album(a, entry.id).songs }.getOrDefault(emptyList()) } }.awaitAll().flatten()
        }
        val count = albums.size
        return ServerCollection(
            name = o.str("name") ?: "Artist",
            subtitle = if (count == 1) "1 album" else "$count albums",
            coverUrl = o.str("artistImageUrl") ?: a.coverUrl(o.str("coverArt") ?: id),
            songs = songs,
            albums = albums,
        )
    }

    override suspend fun playlist(id: String): ServerCollection {
        val a = account()
        val o = Subsonic.call(a, "getPlaylist", mapOf("id" to id)).objAt("playlist") ?: throw SubsonicException(70, "Playlist not found")
        val p = Subsonic.playlist(o, a)
        return ServerCollection(p?.name ?: "Playlist", p?.owner?.let { "By $it" } ?: "", p?.coverUrl, Subsonic.songs(o, "entry", a))
    }

    override suspend fun randomSongs(size: Int) = randomSongs(account(), size)

    private suspend fun randomSongs(a: NavidromeAccount, size: Int): List<VideoItem> {
        return Subsonic.songs(Subsonic.call(a, "getRandomSongs", mapOf("size" to "$size")).objAt("randomSongs"), "song", a)
    }

    private suspend fun accountFor(server: NavidromeServer) = account().also {
        if (it.server != server) throw IOException("The server changed. Open the mix again.")
    }

    override suspend fun mix(kind: ServerMix, server: NavidromeServer): List<VideoItem> = withContext(Dispatchers.Default) {
        val a = accountFor(server)
        val pools = when (kind) {
            ServerMix.RANDOM -> listOf(randomSongs(a, 100))
            ServerMix.STARRED -> listOf(Subsonic.songs(Subsonic.call(a, "getStarred2").objAt("starred2"), "song", a))
            ServerMix.REPEAT, ServerMix.FRESH -> {
                val sort = if (kind == ServerMix.REPEAT) AlbumSort.FREQUENT else AlbumSort.NEWEST
                // Bound both fan-out and the amount of work on large libraries.
                albums(a, sort, 0, 9).distinctBy { it.id }.take(9).chunked(3).flatMap { group ->
                    group.map { async { album(a, it.id).songs } }.awaitAll()
                }
            }
        }
        sequenceMix(pools)
    }

    override suspend fun saveMix(server: NavidromeServer, name: String, songIds: List<String>) {
        val url = Subsonic.newPlaylistUrl(accountFor(server), name, songIds)
        Subsonic.request(url, write = true)
    }

    private companion object {
        const val MAX_ARTIST_ALBUMS = 12
    }

    override suspend fun search(query: String): ServerSearchResults {
        val q = query.trim()
        if (q.isEmpty()) return ServerSearchResults()
        val a = account()
        val r = Subsonic.call(a, "search3", mapOf("query" to q, "artistCount" to "8", "albumCount" to "12", "songCount" to "40")).objAt("searchResult3")
        return ServerSearchResults(Subsonic.artists(r, "artist", a), Subsonic.albums(r, "album", a), Subsonic.songs(r, "song", a))
    }
}
