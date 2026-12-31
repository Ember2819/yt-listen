package dev.ytlisten.extract

import dev.ytlisten.core.AudioQuality
import dev.ytlisten.core.ChannelItem
import dev.ytlisten.core.SearchItem
import dev.ytlisten.core.XId
import dev.ytlisten.core.sourceUrl
import dev.ytlisten.data.LibraryBackup
import dev.ytlisten.download.LocalDownloadServer
import dev.ytlisten.ui.common.findSupportedLink
import dev.ytlisten.ui.common.friendlyError
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLDecoder
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

private val POSTED = DateTimeFormatter.ofPattern("EEE MMM dd HH:mm:ss Z yyyy", Locale.ENGLISH)

class XLinksTest {
    @Test fun links() {
        mapOf(
            "https://x.com/NASA" to XLinks.Ref.Account("NASA"),
            "x.com/NASA/" to XLinks.Ref.Account("NASA"),
            "https://twitter.com/NASA/media?lang=en" to XLinks.Ref.Account("NASA"),
            "https://x.com/NASA/status/123456" to XLinks.Ref.Post("123456"),
            "Watch this https://mobile.twitter.com/NASA/status/123456?s=20." to XLinks.Ref.Post("123456"),
            "https://x.com/NASA/status/123456/video/2" to XLinks.Ref.Post("123456", 2),
            "https://x.com/i/status/123456" to XLinks.Ref.Post("123456"),
            "https://x.com/i/web/status/123456" to XLinks.Ref.Post("123456"),
            "https://x.com/i/broadcasts/1abcDEF23" to XLinks.Ref.Broadcast("1abcDEF23"),
        ).forEach { (text, ref) -> assertEquals(text, ref, XLinks.parse(text)) }
    }

    @Test fun otherPagesAndSites() {
        listOf(
            "https://x.com/home", "https://x.com/i/flow/login", "https://x.com/search?q=nasa", "https://netflix.com/title",
            "https://example.com/x.com/NASA", "https://x.com", "nasa", "me@x.com/nasa", "https://x.com/NASA/followers",
        ).forEach { assertNull(it, XLinks.parse(it)) }
    }

    @Test fun usernames() {
        assertEquals("NASA", XLinks.username(" @NASA "))
        assertEquals("the_all_in", XLinks.username("the_all_in"))
        assertEquals("NASA", XLinks.username("https://x.com/NASA"))
        listOf("", "@", "two words", "sixteen_letters_", "dash-ed", "https://x.com/NASA/status/1").forEach { assertNull(it, XLinks.username(it)) }
    }

    @Test fun ids() {
        assertEquals("https://x.com/i/status/12/video/2", sourceUrl("x.v.12.2"))
        assertEquals("https://x.com/i/broadcasts/1abcDEF23", sourceUrl("x.b.1abcDEF23"))
        assertEquals("https://x.com/nasa", ChannelItem(XId.account("NASA")!!, "NASA", null).url)
        assertNull(XId.account("not a name"))
        // An 11-character YouTube id can start with "x-" but an account never plays, and a video never opens a channel.
        assertFalse(XId.isTrack("x-abcdefghi"))
        assertTrue(LibraryBackup.isSupportedTrackId("x.v.12.2"))
        assertTrue(LibraryBackup.isSupportedTrackId("x.b.1abcDEF23"))
        assertEquals("https://pbs.twimg.com/media/A1.jpg", LibraryBackup.exportedThumbnail("x.v.12.2", "https://pbs.twimg.com/media/A1.jpg"))
    }

    @Test fun sharedWithOtherLinks() {
        val ids = listOf("x.v.12.1", "dQw4w9WgXcQ", "x.b.1abcDEF23")
        val text = "Launches\n3 tracks\n" + YouTubeLinks.playlistUrls(ids).joinToString("\n")
        assertEquals(YouTubeLinks.Collection("Launches", ids), YouTubeLinks.collection(text))
        assertEquals("https://x.com/NASA/status/12", findSupportedLink("Look: https://x.com/NASA/status/12, wow"))
    }
}

class HlsMasterTest {
    private val url = "https://video.example/a/b/master.m3u8?tag=1"

    @Test fun audioOnItsOwnIsPreferred() {
        val text = """
            #EXTM3U
            #EXT-X-MEDIA:NAME="Audio",TYPE=AUDIO,GROUP-ID="audio-32000",AUTOSELECT=YES,URI="/a/32.m3u8"
            #EXT-X-MEDIA:NAME="Audio",TYPE=AUDIO,GROUP-ID="audio-128000",AUTOSELECT=YES,URI="/a/128.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=300000,CODECS="mp4a.40.2,avc1.4D401E",AUDIO="audio-32000"
            /v/320.m3u8
        """.trimIndent()
        assertEquals(HlsMaster.Choice("https://video.example/a/128.m3u8", 128_000, false), HlsMaster.pick(url, text, AudioQuality.BEST))
        assertEquals("https://video.example/a/32.m3u8", HlsMaster.pick(url, text, AudioQuality.DATA_SAVER)?.url)
    }

    @Test fun otherwiseTheSmallestVideoWithSound() {
        val text = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=5000000,CODECS="avc1.640028,mp4a.40.2",RESOLUTION=1920x1080
            hd.m3u8?x=1
            #EXT-X-STREAM-INF:BANDWIDTH=1200000,CODECS="avc1.640028,mp4a.40.2",RESOLUTION=854x480
            sd.m3u8?x=1
            #EXT-X-STREAM-INF:BANDWIDTH=100000,CODECS="avc1.640028"
            silent.m3u8
        """.trimIndent()
        assertEquals(HlsMaster.Choice("https://video.example/a/b/sd.m3u8?x=1", 0, true), HlsMaster.pick(url, text, AudioQuality.BEST))
        assertNull(HlsMaster.pick(url, "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1,CODECS=\"avc1\"\nsilent.m3u8", AudioQuality.BEST))
        assertThrows(java.io.IOException::class.java) { HlsMaster.pick(url, "<html>", AudioQuality.BEST) }
    }
}

/** The shape of X's answers, with made-up posts. */
class XClientTest {
    private val server = LocalDownloadServer()
    private val x = XClient(api = server.url)

    @After fun close() = server.close()

    private val user = """{"__typename":"User","rest_id":"11","core":{"name":"Slow &amp; Low","screen_name":"SlowLow"},
        "avatar":{"image_url":"https://pbs.twimg.com/profile_images/1/a_normal.jpg"},
        "legacy":{"description":"Sets https://t.co/abc","followers_count":412,"profile_banner_url":"https://pbs.twimg.com/profile_banners/11/1"}}"""
    private val other = """{"__typename":"User","rest_id":"22","core":{"name":"Other","screen_name":"other"}}"""

    private fun video(url: String = "https://video.twimg.com/a.m3u8", type: String = "video") =
        """{"type":"$type","media_url_https":"https://pbs.twimg.com/media/A.jpg","video_info":{"duration_millis":61500,"variants":[
            {"content_type":"application/x-mpegURL","url":"$url"},{"content_type":"video/mp4","bitrate":256000,"url":"https://video.twimg.com/a.mp4"}]}}"""

    private fun post(id: String, day: Int, text: String = "Post $id", media: List<String> = listOf(video()), by: String = user, legacy: String = "", extra: String = "") =
        """{"__typename":"Tweet","rest_id":"$id","core":{"user_results":{"result":$by}},"views":{"count":"77"}$extra,
            "legacy":{"created_at":"${POSTED.format(ZonedDateTime.of(2020, 10, day, 10, 0, 0, 0, ZoneOffset.UTC))}","full_text":"$text","extended_entities":{"media":[${media.joinToString()}]}$legacy}}"""

    private fun card(broadcast: String, owner: String) =
        ""","card":{"legacy":{"name":"3691233323:broadcast","binding_values":[
            {"key":"broadcast_id","value":{"string_value":"$broadcast"}},{"key":"broadcaster_username","value":{"string_value":"$owner"}},
            {"key":"broadcast_title","value":{"string_value":"Live $broadcast"}},
            {"key":"broadcast_thumbnail_large","value":{"image_value":{"url":"https://pbs.twimg.com/media/B_1?format=jpg&name=medium"}}}]}}"""

    private fun entry(post: String) = """{"content":{"itemContent":{"tweet_results":{"result":$post}}}}"""
    private fun timeline(posts: List<String>, cursor: String?) = """{"data":{"user":{"result":{"timeline_v2":{"timeline":{"instructions":[
        {"type":"TimelinePinEntry","entry":${entry(post("1", 1, "Pinned"))}},
        {"type":"TimelineAddEntries","entries":[${(posts.map(::entry) + listOfNotNull(cursor?.let { """{"content":{"cursorType":"Bottom","value":"$it"}}""" })).joinToString()}]}]}}}}}}"""

    private fun broadcast(id: String, state: String = "Ended", replay: Boolean = true, end: Long = 1_603_000_000_000) =
        """{"data":{"broadcast":{"broadcast_id":"$id","status":"Late set","media_key":"28_1","state":"$state","available_for_replay":$replay,
            "start_time":"${end - 7_200_000}","end_time":"$end","total_watched":"900","user_results":{"result":$user}}}}"""

    /** Answers guest activation with g1, g2… and everything else through [reply]: its path, its variables and the token. */
    private fun serve(reply: (path: String, variables: String, token: String) -> Pair<String, String>) {
        var guests = 0
        server.serve { lines ->
            val path = lines.first().split(' ')[1]
            if (path == "/1.1/guest/activate.json") return@serve "200 OK" to """{"guest_token":"g${++guests}"}""".toByteArray()
            val token = lines.first { it.startsWith("x-guest-token", ignoreCase = true) }.substringAfter(": ")
            val (status, body) = reply(path.substringBefore('?').substringAfterLast('/'), URLDecoder.decode(path.substringAfter("variables=", ""), "UTF-8"), token)
            status to body.toByteArray()
        }
    }

    private fun failure(block: suspend () -> Unit): String = runBlocking { friendlyError(checkNotNull(runCatching { block() }.exceptionOrNull())) }

    @Test fun anAccountListsItsOwnVideosAndLivestreams() = runBlocking {
        serve { path, variables, _ ->
            "200 OK" to when (path) {
                "UserByScreenName" -> """{"data":{"user":{"result":$user}}}"""
                "UserTweets" -> if ("\"cursor\":\"next\"" in variables) timeline(emptyList(), "after") else timeline(
                    listOf(
                        post("5", 5, "New &amp; long https://t.co/x"),
                        post("6", 6, media = listOf(video(), video())),
                        post("7", 7, media = listOf(video(type = "animated_gif"))),
                        post("8", 8, legacy = ""","retweeted_status_result":{"result":{}}"""),
                        post("9", 9, by = other),
                        post("10", 10, media = emptyList(), extra = card("replay1", "slowlow")),
                        post("11", 11, media = emptyList(), extra = card("theirs1", "other")),
                        post("12", 12, media = emptyList(), extra = card("norepl1", "SlowLow")),
                    ),
                    "next",
                )
                else -> if ("replay1" in variables) broadcast("replay1") else broadcast("norepl1", replay = false)
            }
        }
        val details = x.channel("slowlow")
        assertEquals(ChannelItem("x-slowlow", "Slow & Low", "https://pbs.twimg.com/profile_images/1/a_400x400.jpg", 412, "Sets"), details.channel)
        val videos = details.videos.items
        assertEquals(listOf("x.b.replay1", "x.v.6.1", "x.v.6.2", "x.v.5.1"), videos.map { it.id })
        val replay = videos[0]
        assertEquals("Late set", replay.title)
        assertEquals(7200, replay.durationSec)
        assertFalse(replay.isLive)
        assertEquals("https://pbs.twimg.com/media/B_1.jpg", replay.thumbnailUrl)
        assertEquals("Post 6 (2 of 2)", videos[2].title)
        with(videos[3]) {
            assertEquals("New & long", title)
            assertEquals(62, durationSec)
            assertEquals(77, viewCount)
            assertEquals("x-slowlow", channelId)
        }
        // A page without posts is the end, whatever cursor it hands out.
        val last = x.videos("slowlow", details.videos.nextPage as XClient.Cursor)
        assertTrue(last.items.isEmpty())
        assertNull(last.nextPage)
    }

    @Test fun anExpiredGuestTokenIsRenewedOnce() = runBlocking {
        val tokens = mutableListOf<String>()
        serve { _, _, token ->
            tokens += token
            if (token == "g1") "403 Forbidden" to "{}" else "200 OK" to """{"data":{"user":{"result":$user}}}"""
        }
        val found = x.open(XLinks.Ref.Account("slowlow")) as SearchItem.Channel
        assertEquals("Slow & Low", found.channel.name)
        assertEquals(listOf("g1", "g2"), tokens)
    }

    @Test fun refusalsAreExplainedAndNotRetriedForever() {
        var status = "429 Too Many Requests"
        var body = "{}"
        var requests = 0
        serve { _, _, _ -> requests++; status to body }
        assertTrue("limiting" in failure { x.channel("slowlow") })
        assertEquals(1, requests)
        status = "403 Forbidden"
        assertTrue("signed-out" in failure { x.channel("slowlow") })
        assertEquals(3, requests)
        status = "404 Not Found"
        assertTrue("update" in failure { x.channel("slowlow") })
        status = "200 OK"
        body = """{"data":{}}"""
        assertEquals("There's no account called @slowlow on X.", failure { x.channel("slowlow") })
        body = """{"data":{"user":{"result":${user.replace("\"legacy\":{", "\"legacy\":{\"protected\":true,")}}}}"""
        assertEquals("@SlowLow keeps their posts private.", failure { x.channel("slowlow") })
        body = """{"data":{"tweetResult":{}}}"""
        assertEquals("That post is gone or private.", failure { x.open(XLinks.Ref.Post("5")) })
        body = """{"data":{"tweetResult":{"result":{"__typename":"TweetUnavailable","reason":"NsfwLoggedOut"}}}}"""
        assertEquals("X only shows that post to people who sign in.", failure { x.open(XLinks.Ref.Post("5")) })
        body = """{"data":{"tweetResult":{"result":${post("5", 5, media = emptyList())}}}}"""
        assertEquals("That post has no video.", failure { x.open(XLinks.Ref.Post("5")) })
    }

    @Test fun videosAndReplaysResolveToAudio() = runBlocking {
        val master = "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"audio-64000\",URI=\"/64.m3u8\"\n"
        val replay = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1200000,CODECS=\"avc1.640028,mp4a.40.2\"\nsd.m3u8\n"
        server.serve { lines ->
            val path = lines.first().split(' ')[1].substringBefore('?')
            "200 OK" to when (path.substringAfterLast('/')) {
                "activate.json" -> """{"guest_token":"g"}"""
                "TweetResultByRestId" -> """{"data":{"tweetResult":{"result":${post("5", 5, media = listOf(video(), video("${server.url}/v/master.m3u8")))}}}}"""
                "BroadcastQuery" -> broadcast("replay1")
                "28_1" -> """{"source":{"noRedirectPlaybackUrl":"${server.url}/live/master.m3u8"}}"""
                else -> if (path.startsWith("/live")) replay else master
            }.toByteArray()
        }
        val backend = XBackend(x)
        with(backend.resolve("x.v.5.2", AudioQuality.BEST)) {
            assertEquals("${server.url}/64.m3u8", url)
            assertEquals("m4a", ext)
            assertTrue(isHls)
            assertFalse(isLive)
        }
        with(backend.resolve("x.b.replay1", AudioQuality.BEST)) {
            assertEquals("${server.url}/live/sd.m3u8", url)
            assertEquals("Late set", title)
            assertEquals(7200, durationSec)
        }
    }

    @Test fun aLivestreamWithoutAReplayCannotPlay() {
        serve { _, _, _ -> "200 OK" to broadcast("norepl1", replay = false) }
        assertEquals("That livestream has no replay.", failure { XBackend(x).resolve("x.b.norepl1", AudioQuality.BEST) })
    }
}
