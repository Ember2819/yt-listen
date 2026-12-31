package dev.ytlisten.extract

import dev.ytlisten.core.ChannelDetails
import dev.ytlisten.core.ChannelItem
import dev.ytlisten.core.Page
import dev.ytlisten.core.SearchItem
import dev.ytlisten.core.VideoItem
import dev.ytlisten.core.XId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** Links to X (and twitter.com): a post, a livestream or an account. Never touches the network. */
object XLinks {
    sealed interface Ref {
        /** [index] is the video the link names, counted from 1, when it names one. */
        data class Post(val id: String, val index: Int? = null) : Ref
        data class Broadcast(val id: String) : Ref
        data class Account(val username: String) : Ref
    }

    private val PAGE = Regex("""(?i)(?<![\w.@/-])(?:https?://)?(?:www\.|mobile\.|m\.)?(?:x|twitter)\.com/([^\s<>"'?#]+)(?:[?#][^\s<>"']*)?""")
    private val USERNAME = Regex("^[A-Za-z0-9_]{1,15}$")
    private val POST_ID = Regex("^[0-9]{1,20}$")
    private val BROADCAST_ID = Regex("^[A-Za-z0-9]{5,40}$")

    /** First path segments that are X's own pages, not an account. */
    private val RESERVED = setOf(
        "i", "home", "explore", "search", "settings", "notifications", "messages", "intent", "share", "hashtag", "compose",
        "login", "signup", "logout", "tos", "privacy", "about", "jobs", "download", "account",
    )
    private val ACCOUNT_TABS = setOf("media", "with_replies", "highlights", "articles", "videos", "live")

    fun parse(text: String): Ref? = PAGE.findAll(text).firstNotNullOfOrNull { ref(it.groupValues[1]) }

    /** The first link in [text] that [parse] understands. */
    fun find(text: String?): String? =
        text?.let { t -> PAGE.findAll(t).firstOrNull { ref(it.groupValues[1]) != null }?.value?.let(MusicLinks::trimLink) }

    /** Where each link to one post or livestream in [text] starts, with its [XId]. */
    fun tracks(text: String): List<Pair<Int, String>> = PAGE.findAll(text).mapNotNull { m ->
        val id = when (val ref = ref(m.groupValues[1])) {
            is Ref.Post -> XId.video(ref.id, ref.index ?: 1)
            is Ref.Broadcast -> XId.broadcast(ref.id)
            else -> null
        }
        id?.let { m.range.first to it }
    }.toList()

    /** The username someone typed, with or without its @, or the one in a link to an account. */
    fun username(text: String): String? {
        val typed = text.trim().removePrefix("@")
        return typed.takeIf { USERNAME.matches(it) } ?: (parse(text) as? Ref.Account)?.username
    }

    private fun ref(path: String): Ref? {
        val parts = MusicLinks.trimLink(path).split('/').filter { it.isNotEmpty() }
        val first = parts.firstOrNull() ?: return null
        val rest = if (first.equals("i", ignoreCase = true) && parts.getOrNull(1).equals("web", ignoreCase = true)) parts.drop(2) else parts.drop(1)
        val kind = rest.firstOrNull()?.lowercase()
        val id = rest.getOrNull(1)
        return when {
            kind == "status" || kind == "statuses" -> id?.takeIf { POST_ID.matches(it) }?.let {
                Ref.Post(it, rest.getOrNull(3)?.toIntOrNull()?.takeIf { n -> rest[2].equals("video", ignoreCase = true) && n in 1..9 })
            }
            first.equals("i", ignoreCase = true) && kind == "broadcasts" -> id?.takeIf { BROADCAST_ID.matches(it) }?.let { Ref.Broadcast(it) }
            first.lowercase() in RESERVED || !USERNAME.matches(first) -> null
            kind == null || kind in ACCOUNT_TABS -> Ref.Account(first)
            else -> null
        }
    }
}

/** X answered, but there's nothing to play. [message] is for the listener. */
class XException(message: String, cause: Throwable? = null) : IOException(message, cause)

internal data class XAccount(
    val restId: String, val username: String, val name: String, val avatarUrl: String?, val bannerUrl: String?,
    val bio: String?, val followers: Long, val isPrivate: Boolean,
) {
    val channelId get() = XId.account(username)
}

/** A playable thing in a post. [hls] and [files] are where its media is; a livestream has neither until it is looked up. */
internal data class XMedia(val item: VideoItem, val postedAt: Long, val hls: String? = null, val files: List<Pair<Long, String>> = emptyList())

internal data class XBroadcast(
    val id: String, val title: String?, val mediaKey: String?, val live: Boolean, val replay: Boolean,
    val startedAt: Long, val endedAt: Long, val watched: Long, val imageUrl: String?, val account: XAccount?,
) {
    val durationSec get() = if (!live && startedAt > 0 && endedAt > startedAt) (endedAt - startedAt) / 1000 else -1
}

/** Reads the JSON X's own site uses. Fields move around between its versions, so both known places are tried. */
internal object XJson {
    private val POSTED = DateTimeFormatter.ofPattern("EEE MMM dd HH:mm:ss Z yyyy", Locale.ENGLISH)
    private val SHORT_LINK = Regex("""https?://t\.co/\w+""")
    private const val MAX_TITLE = 160

    fun account(user: JsonObject?): XAccount? {
        val legacy = user?.objAt("legacy")
        val core = user?.objAt("core")
        return XAccount(
            restId = user?.str("rest_id") ?: return null,
            username = core?.str("screen_name") ?: legacy?.str("screen_name") ?: return null,
            name = unescape(core?.str("name") ?: legacy?.str("name") ?: ""),
            // The address ends in a size; the plain one is a thumbnail.
            avatarUrl = (user.objAt("avatar")?.str("image_url") ?: legacy?.str("profile_image_url_https"))?.replace("_normal.", "_400x400."),
            bannerUrl = (user.objAt("banner")?.str("image_url") ?: legacy?.str("profile_banner_url"))?.let { "$it/1500x500" },
            bio = (user.objAt("profile_bio")?.str("description") ?: legacy?.str("description"))?.let { unescape(it.replace(SHORT_LINK, "")).trim() },
            followers = legacy?.long("followers_count") ?: -1,
            isPrivate = (user.objAt("privacy")?.bool("protected") ?: legacy?.bool("protected")) == true,
        )
    }

    /** A page of an account's timeline: its posts in order, and where the next page starts. The pinned post is left out, being an old one. */
    fun timeline(root: JsonObject): Pair<List<JsonObject>, String?> {
        val result = root.objAt("data")?.objAt("user")?.objAt("result")
        val timeline = (result?.objAt("timeline_v2") ?: result?.objAt("timeline"))?.objAt("timeline")
            ?: throw XException("X didn't share this account's posts.")
        val posts = ArrayList<JsonObject>()
        var next: String? = null
        val entries = timeline.arrAt("instructions").orEmpty().mapNotNull { it.obj() }
            .filter { it.str("type") == "TimelineAddEntries" }.flatMap { it.arrAt("entries").orEmpty() }
        for (entry in entries) {
            val content = entry.obj()?.objAt("content") ?: continue
            if (content.str("cursorType") == "Bottom") next = content.str("value")
            val thread = content.arrAt("items").orEmpty().map { it.obj()?.objAt("item")?.objAt("itemContent") }
            (thread + content.objAt("itemContent")).mapNotNullTo(posts) { post(it?.objAt("tweet_results")?.objAt("result")) }
        }
        return posts to next
    }

    /** The post itself, out of the wrapper X puts around some; null when it was withheld. */
    fun post(result: JsonObject?): JsonObject? = when (result?.str("__typename")) {
        "TweetWithVisibilityResults" -> result.objAt("tweet")
        else -> result
    }?.takeIf { it.objAt("legacy") != null }

    fun author(post: JsonObject): XAccount? = account(post.objAt("core")?.objAt("user_results")?.objAt("result"))

    fun isRepost(post: JsonObject) = post.objAt("legacy")?.objAt("retweeted_status_result") != null

    /** The videos attached to [post], or the livestream it links to. */
    fun media(post: JsonObject, now: Long): List<XMedia> {
        val legacy = post.objAt("legacy") ?: return emptyList()
        val postId = post.str("rest_id") ?: legacy.str("id_str") ?: return emptyList()
        val author = author(post)
        val postedAt = legacy.str("created_at")?.let { runCatching { ZonedDateTime.parse(it, POSTED).toInstant().toEpochMilli() }.getOrNull() } ?: 0
        val item = VideoItem(
            id = "", title = title(legacy.str("full_text"), author), channelName = author?.name.orEmpty(), channelId = author?.channelId,
            durationSec = -1, thumbnailUrl = null, viewCount = post.objAt("views")?.long("count") ?: -1, uploadedText = ago(postedAt, now),
        )
        broadcastCard(post)?.let { card ->
            // A post can also point at someone else's livestream, which belongs on their page.
            val owner = card.str("broadcaster_username")
            if (owner != null && !owner.equals(author?.username, ignoreCase = true)) return emptyList()
            val id = card.str("broadcast_id")?.let(XId::broadcast) ?: return emptyList()
            return listOf(
                XMedia(
                    item.copy(id = id, title = card.str("broadcast_title")?.let(::unescape) ?: item.title, thumbnailUrl = plainImage(card.str("broadcast_thumbnail_large"))),
                    postedAt,
                ),
            )
        }
        // GIFs are silent; X calls them animated_gif.
        val videos = (legacy.objAt("extended_entities")?.arrAt("media")).orEmpty().mapNotNull { it.obj() }.filter { it.str("type") == "video" }
        return videos.mapIndexedNotNull { i, media ->
            val info = media.objAt("video_info") ?: return@mapIndexedNotNull null
            val variants = info.arrAt("variants").orEmpty().mapNotNull { it.obj() }
            XMedia(
                item.copy(
                    id = XId.video(postId, i + 1) ?: return@mapIndexedNotNull null,
                    title = if (videos.size > 1) "${item.title} (${i + 1} of ${videos.size})" else item.title,
                    durationSec = info.long("duration_millis")?.let { (it + 500) / 1000 } ?: -1,
                    thumbnailUrl = media.str("media_url_https"),
                ),
                postedAt,
                hls = variants.firstOrNull { it.str("content_type") == "application/x-mpegURL" }?.str("url"),
                files = variants.filter { it.str("content_type") == "video/mp4" }.mapNotNull { v -> v.str("url")?.let { (v.long("bitrate") ?: 0L) to it } },
            )
        }
    }

    fun broadcast(root: JsonObject): XBroadcast? {
        val b = root.objAt("data")?.objAt("broadcast") ?: return null
        return XBroadcast(
            id = b.str("broadcast_id") ?: return null,
            title = b.str("status")?.let(::unescape),
            mediaKey = b.str("media_key"),
            live = b.str("state").equals("Running", ignoreCase = true),
            replay = b.str("state")?.lowercase() in setOf("ended", "timedout") && b.bool("available_for_replay") == true,
            startedAt = b.long("start_time") ?: 0,
            endedAt = b.long("end_time") ?: b.long("ping_time") ?: 0,
            watched = b.long("total_watched") ?: -1,
            imageUrl = plainImage(b.str("pre_live_slate_url") ?: b.str("image_url")),
            account = account(b.objAt("user_results")?.objAt("result")),
        )
    }

    /** The values of [post]'s card when that card is a livestream. */
    private fun broadcastCard(post: JsonObject): JsonObject? {
        val card = post.objAt("card")?.objAt("legacy") ?: return null
        if (card.str("name")?.substringAfterLast(':') != "broadcast") return null
        return buildJsonObject {
            for (binding in card.arrAt("binding_values").orEmpty()) {
                val value = binding.obj()?.objAt("value") ?: continue
                val text = value.str("string_value") ?: value.objAt("image_value")?.str("url") ?: continue
                put(binding.obj()?.str("key") ?: continue, JsonPrimitive(text))
            }
        }
    }

    /** `media/ID?format=jpg&name=medium` as `media/ID.jpg`, the same image at an address a backup can keep. */
    private fun plainImage(url: String?): String? {
        val m = url?.let { IMAGE.matchEntire(it) } ?: return url
        return "${m.groupValues[1]}.${m.groupValues[2]}"
    }

    private val IMAGE = Regex("""(https://pbs\.twimg\.com/media/[\w-]+)\?(?:.*&)?format=(\w+).*""")

    /** Posts have no title, so their text stands in for one. */
    fun title(text: String?, author: XAccount?): String {
        val plain = unescape(text.orEmpty().replace(SHORT_LINK, "")).replace(Regex("\\s+"), " ").trim()
        if (plain.isEmpty()) return author?.let { "Video by ${it.name.ifEmpty { "@${it.username}" }}" } ?: "Video on X"
        if (plain.length <= MAX_TITLE) return plain
        return plain.take(MAX_TITLE).substringBeforeLast(' ').trimEnd() + "\u2026"
    }

    private fun unescape(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")

    /** "3 days ago", the way YouTube puts it. */
    fun ago(at: Long, now: Long): String? {
        if (at <= 0) return null
        val minutes = (now - at).coerceAtLeast(0) / 60_000
        val (count, unit) = when {
            minutes < 60 -> minutes to "minute"
            minutes < 60 * 24 -> minutes / 60 to "hour"
            minutes < 60 * 24 * 7 -> minutes / (60 * 24) to "day"
            minutes < 60 * 24 * 30 -> minutes / (60 * 24 * 7) to "week"
            minutes < 60 * 24 * 365 -> minutes / (60 * 24 * 30) to "month"
            else -> minutes / (60 * 24 * 365) to "year"
        }
        return if (count < 1) "just now" else "$count $unit${if (count == 1L) "" else "s"} ago"
    }
}

/**
 * Reads X the way its site does for someone who isn't signed in: with a guest token anyone is given. Only public posts
 * are visible that way. Private accounts and posts X limits to signed-in people are reported as such, never worked around.
 */
class XClient(client: OkHttpClient? = null, private val api: String = "https://api.x.com") {
    // Creating the shared client reads the certificate store, which starting the app shouldn't wait for.
    private val client by lazy { client ?: Http.client }

    /** Where the next page of an account's posts starts. */
    data class Cursor(val userId: String, val value: String)

    private val tokenLock = Mutex()
    private var token: String? = null
    private val userIds = ConcurrentHashMap<String, String>()

    suspend fun channel(username: String): ChannelDetails {
        val account = account(username)
        val channel = channelItem(account)
        return ChannelDetails(channel, account.bannerUrl, posts(account.restId, null))
    }

    /** An account's own videos and livestreams, newest first within each page. */
    suspend fun videos(username: String, cursor: Cursor?): Page<VideoItem> =
        posts(cursor?.userId ?: userIds[username.lowercase()] ?: account(username).restId, cursor?.value)

    /** What an X link points to. */
    suspend fun open(ref: XLinks.Ref): SearchItem = when (ref) {
        is XLinks.Ref.Account -> SearchItem.Channel(channelItem(account(ref.username)))
        is XLinks.Ref.Broadcast -> SearchItem.Video(broadcastItem(broadcast(ref.id)))
        is XLinks.Ref.Post -> {
            val media = post(ref.id)
            val chosen = media.getOrNull((ref.index ?: 1) - 1) ?: throw XException("That post has no video.")
            val live = XId.broadcastPart(chosen.item.id)
            SearchItem.Video(if (live != null) broadcastItem(broadcast(live)) else chosen.item)
        }
    }

    /** The playable media in one post, in order. */
    internal suspend fun post(id: String): List<XMedia> {
        val root = graphql(
            POST_QUERY, "tweetId" to JsonPrimitive(id), "withCommunity" to JsonPrimitive(false),
            "includePromotedContent" to JsonPrimitive(false), "withVoice" to JsonPrimitive(false),
        )
        val result = root.objAt("data")?.objAt("tweetResult")?.objAt("result") ?: throw XException("That post is gone or private.")
        val post = XJson.post(result) ?: throw XException(
            if (result.str("reason")?.startsWith("Nsfw") == true) "X only shows that post to people who sign in." else "That post is gone or private.",
        )
        return XJson.media(post, System.currentTimeMillis())
    }

    internal suspend fun broadcast(id: String): XBroadcast =
        XJson.broadcast(graphql(BROADCAST_QUERY, "id" to JsonPrimitive(id))) ?: throw XException("That livestream is gone.")

    /** The HLS address of a livestream or its replay. */
    internal suspend fun broadcastStream(broadcast: XBroadcast): String {
        if (!broadcast.live && !broadcast.replay) throw XException("That livestream has no replay.")
        val key = broadcast.mediaKey ?: throw XException("That livestream has no replay.")
        val source = get("$api/1.1/live_video_stream/status/$key").objAt("source")
        val url = source?.str("noRedirectPlaybackUrl") ?: source?.str("location") ?: throw XException("That livestream has no replay.")
        if ("/geoblocked/" in url) throw XException("That livestream isn't available in your country.")
        return url
    }

    internal fun broadcastItem(b: XBroadcast) = VideoItem(
        id = XId.broadcast(b.id) ?: throw XException("That livestream is gone."),
        title = b.title ?: XJson.title(null, b.account).replaceFirst("Video", "Livestream"),
        channelName = b.account?.name.orEmpty(),
        channelId = b.account?.channelId,
        durationSec = b.durationSec,
        thumbnailUrl = b.imageUrl,
        viewCount = b.watched,
        uploadedText = XJson.ago(if (b.live) b.startedAt else b.endedAt, System.currentTimeMillis()),
        isLive = b.live,
    )

    private fun channelItem(a: XAccount) = ChannelItem(
        id = a.channelId ?: throw XException("There's no account called @${a.username} on X."),
        name = a.name.ifEmpty { "@${a.username}" }, avatarUrl = a.avatarUrl, subscriberCount = a.followers, description = a.bio,
    )

    private suspend fun account(username: String): XAccount {
        val user = graphql(USER_QUERY, "screen_name" to JsonPrimitive(username)).objAt("data")?.objAt("user")?.objAt("result")
            ?: throw XException("There's no account called @$username on X.")
        val account = XJson.account(user) ?: throw XException("X has suspended or hidden @$username.")
        if (account.isPrivate) throw XException("@${account.username} keeps their posts private.")
        userIds[username.lowercase()] = account.restId
        return account
    }

    private suspend fun posts(userId: String, cursor: String?): Page<VideoItem> {
        val variables = listOfNotNull(
            "userId" to JsonPrimitive(userId), "count" to JsonPrimitive(40), "includePromotedContent" to JsonPrimitive(false),
            "withQuickPromoteEligibilityTweetFields" to JsonPrimitive(false), "withVoice" to JsonPrimitive(true),
            cursor?.let { "cursor" to JsonPrimitive(it) },
        )
        val (posts, next) = XJson.timeline(graphql(POSTS_QUERY, *variables.toTypedArray()))
        val now = System.currentTimeMillis()
        val media = posts.filter { !XJson.isRepost(it) && XJson.author(it)?.restId == userId }.flatMap { XJson.media(it, now) }.distinctBy { it.item.id }
        // X keeps handing out cursors past the last post, so a page without posts is the end.
        return Page(withLivestreams(media), next?.takeIf { posts.isNotEmpty() && it != cursor }?.let { Cursor(userId, it) })
    }

    /** A card doesn't say how long a livestream ran or whether it can be replayed; look each one up and drop those that can't. */
    private suspend fun withLivestreams(media: List<XMedia>): List<VideoItem> = coroutineScope {
        val gate = Semaphore(4)
        media.map { m ->
            async {
                val id = XId.broadcastPart(m.item.id) ?: return@async m.postedAt to m.item
                try {
                    val b = gate.withPermit { broadcast(id) }
                    if (!b.live && !b.replay) return@async null
                    val item = broadcastItem(b)
                    // A replay counts as new when the livestream ends. Sorting by that keeps auto-add from passing over
                    // one that was still running at the last check.
                    maxOf(m.postedAt, b.endedAt.takeIf { !b.live } ?: 0) to item.copy(
                        thumbnailUrl = m.item.thumbnailUrl ?: item.thumbnailUrl, channelName = m.item.channelName, channelId = m.item.channelId,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    m.postedAt to m.item // playing it looks it up again
                }
            }
        }.awaitAll().filterNotNull().sortedByDescending { it.first }.map { it.second }
    }

    // ---- requests ----

    private suspend fun graphql(query: String, vararg variables: Pair<String, JsonPrimitive>): JsonObject {
        val root = get("$api/graphql/$query".toHttpUrl().newBuilder().addQueryParameter("variables", JsonObject(variables.toMap()).toString()).build().toString())
        if (root.objAt("data") == null) throw XException("X didn't answer properly. Try again in a moment.")
        return root
    }

    private suspend fun get(url: String): JsonObject {
        var guest = guestToken()
        var renewed = false
        while (true) {
            try {
                val headers = mapOf("Authorization" to "Bearer $SITE_TOKEN", "x-guest-token" to guest)
                return client.getJson(url, headers).obj() ?: throw XException("X didn't answer properly. Try again in a moment.")
            } catch (e: HttpStatusException) {
                // Guest tokens last a few hours.
                if (renewed || e.code !in listOf(401, 403)) throw statusError(e.code)
                renewed = true
                guest = guestToken(expired = guest)
            } catch (e: IOException) {
                throw readable(e)
            }
        }
    }

    private suspend fun guestToken(expired: String? = null): String = tokenLock.withLock {
        token?.takeIf { it != expired }?.let { return it }
        val request = Request.Builder().url("$api/1.1/guest/activate.json").header("User-Agent", Http.BROWSER_UA)
            .header("Authorization", "Bearer $SITE_TOKEN").post(ByteArray(0).toRequestBody()).build()
        val body = try {
            client.newCall(request).await().use { r ->
                if (!r.isSuccessful) throw statusError(r.code)
                withContext(Dispatchers.IO) { r.body?.string() }.orEmpty()
            }
        } catch (e: IOException) {
            throw readable(e)
        }
        val fresh = runCatching { Http.json.parseToJsonElement(body).obj()?.str("guest_token") }.getOrNull()
            ?: throw XException("X isn't letting signed-out visitors in right now.")
        token = fresh
        fresh
    }

    private fun statusError(code: Int) = XException(
        when (code) {
            429 -> "X is limiting requests. Try again in a few minutes."
            401, 403 -> "X isn't letting signed-out visitors in right now."
            404, 422 -> "X changed its site and Listen can't read it. Check for an update."
            else -> "X is having trouble (HTTP $code). Try again in a moment."
        },
    )

    private fun readable(e: IOException) = when (e) {
        is XException, is UnknownHostException, is SocketTimeoutException -> e
        else -> XException("Couldn't reach X. Check the connection and try again.", e)
    }

    private companion object {
        /** The token X's site sends for every visitor. It identifies the site, not a person. */
        const val SITE_TOKEN = "AAAAAAAAAAAAAAAAAAAAANRILgAAAAAAnNwIzUejRCOuH5E6I8xnZz4puTs%3D1Zv7ttfk8LF81IUq16cHjhLTvJu4FA33AGWWjCpTnA"

        // Queries stored on X's side. X answers 404 for one it has retired.
        const val USER_QUERY = "1VOOyvKkiI3FMmkeDNxM9A/UserByScreenName"
        const val POSTS_QUERY = "V7H0Ap3_Hh2FyS75OCDO3Q/UserTweets"
        const val POST_QUERY = "2ICDjqPd81tulZcYrtpTuQ/TweetResultByRestId"
        const val BROADCAST_QUERY = "0THBwNgta8LrS-cno61adw/BroadcastQuery"
    }
}
