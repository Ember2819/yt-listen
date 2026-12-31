package dev.ytlisten.extract

import dev.ytlisten.core.AudioQuality
import dev.ytlisten.core.SearchFilter
import dev.ytlisten.core.SearchItem
import dev.ytlisten.download.ChunkedDownloader
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Offline link parsing tests. */
class YouTubeLinksTest {
    private fun video(s: String) = (YouTubeLinks.parse(s) as? YouTubeLinks.Parsed.Video)?.id
    private fun channel(s: String) = (YouTubeLinks.parse(s) as? YouTubeLinks.Parsed.Channel)?.ref

    @Test fun videos() {
        val id = "dQw4w9WgXcQ"
        listOf(
            "https://www.youtube.com/watch?v=$id",
            "https://youtube.com/watch?feature=share&v=$id&t=10",
            "https://m.youtube.com/watch?v=$id",
            "https://music.youtube.com/watch?v=$id&list=RDAMVM",
            "https://youtu.be/$id?si=abc",
            "youtu.be/$id",
            "https://www.youtube.com/shorts/$id",
            "https://www.youtube.com/live/$id?feature=share",
            "https://www.youtube.com/embed/$id",
            "Check this out! https://youtu.be/$id cool right?",
            id,
        ).forEach { assertEquals(it, id, video(it)) }
    }

    @Test fun channels() {
        assertEquals(ChannelRef.Handle("LinusTechTips"), channel("https://www.youtube.com/@LinusTechTips"))
        assertEquals(ChannelRef.Handle("LinusTechTips"), channel("https://m.youtube.com/@LinusTechTips/videos"))
        assertEquals(ChannelRef.Id("UCXuqSBlHAE6Xw-yeJA0Tunw"), channel("https://www.youtube.com/channel/UCXuqSBlHAE6Xw-yeJA0Tunw"))
        assertEquals(ChannelRef.Id("UCXuqSBlHAE6Xw-yeJA0Tunw"), channel("UCXuqSBlHAE6Xw-yeJA0Tunw"))
        assertEquals(ChannelRef.Custom("LinusTechTips"), channel("https://www.youtube.com/c/LinusTechTips"))
        assertEquals(ChannelRef.User("LinusTechTips"), channel("https://www.youtube.com/user/LinusTechTips"))
        assertEquals(ChannelRef.Handle("mkbhd"), channel("@mkbhd"))
    }

    @Test fun notLinks() {
        assertNull(YouTubeLinks.parse("lofi hip hop radio"))
        assertNull(YouTubeLinks.parse("https://example.com/watch?v=dQw4w9WgXcQ"))
        assertNull(YouTubeLinks.parse("https://www.youtube.com/results?search_query=x"))
    }

    private val a = "dQw4w9WgXcQ"
    private val b = "9bZkp7q19f0"
    private val c = "kJQP7kiw5Fk"

    @Test fun sharedPlaylistKeepsNameAndOrder() {
        val text = "Road trip\n3 tracks\n${YouTubeLinks.watchVideosUrl(listOf(b, a, c))}"
        assertEquals(YouTubeLinks.Collection("Road trip", listOf(b, a, c)), YouTubeLinks.collection(text))
    }

    @Test fun longPlaylistSpansSeveralLinks() {
        val text = "Mix\n${YouTubeLinks.watchVideosUrl(listOf(a, b))}\n${YouTubeLinks.watchVideosUrl(listOf(c, a))}"
        assertEquals(listOf(a, b, c), YouTubeLinks.collection(text)?.ids)
    }

    @Test fun bareWatchVideosLinkHasNoName() {
        assertEquals(YouTubeLinks.Collection(null, listOf(a, b)), YouTubeLinks.collection("https://www.youtube.com/watch_videos?video_ids=$a,$b"))
    }

    @Test fun severalVideoLinksFormACollection() {
        val text = "First\n${YouTubeLinks.shortVideoUrl(a)}\n\nSecond\nhttps://www.youtube.com/watch?v=$b&t=4"
        assertEquals(YouTubeLinks.Collection(null, listOf(a, b)), YouTubeLinks.collection(text))
    }

    @Test fun singleVideoIsNotACollection() {
        assertNull(YouTubeLinks.collection("https://youtu.be/$a?si=xyz"))
        assertEquals(YouTubeLinks.Parsed.Video(a), YouTubeLinks.parse("https://youtu.be/$a?si=xyz"))
    }

    @Test fun watchVideosIsNotMistakenForAChannel() {
        assertNull(YouTubeLinks.parse("https://www.youtube.com/watch_videos?video_ids=$a,$b"))
    }
}

/**
 * Live network smoke test of the in-process NewPipe backend + chunked downloader.
 * Run with: YTLISTEN_LIVE=1 ./gradlew :app:testDebugUnitTest --tests '*LiveSmokeTest*' -i
 */
class LiveSmokeTest {
    private fun live() = assumeTrue("set YTLISTEN_LIVE=1 to run live network tests", System.getenv("YTLISTEN_LIVE") == "1")

    @Test fun newPipeSearchResolveDownload() = runBlocking {
        live()
        val np = NewPipeBackend()

        val t0 = System.currentTimeMillis()
        val page = np.search("rick astley never gonna give you up", SearchFilter.VIDEOS, null)
        val videos = page.items.filterIsInstance<SearchItem.Video>()
        println("SEARCH: ${videos.size} videos in ${System.currentTimeMillis() - t0}ms, next page: ${page.nextPage != null}; first: ${videos.firstOrNull()?.video}")
        assertTrue(videos.isNotEmpty())

        val more = np.search("rick astley never gonna give you up", SearchFilter.VIDEOS, page.nextPage)
        println("SEARCH page 2: ${more.items.size} items")

        val channels = np.search("Veritasium", SearchFilter.CHANNELS, null).items.filterIsInstance<SearchItem.Channel>()
        println("CHANNEL SEARCH: ${channels.size}; first: ${channels.firstOrNull()?.channel}")
        assertTrue(channels.isNotEmpty())

        val sugg = np.suggestions("never gonna")
        println("SUGGESTIONS: ${sugg.take(5)}")

        val ch = np.channel(ChannelRef.Handle("veritasium"))
        println("CHANNEL: ${ch.channel.name} (${ch.channel.id}), ${ch.videos.items.size} videos, first=${ch.videos.items.firstOrNull()?.title}")
        assertTrue(YouTubeLinks.isChannelId(ch.channel.id))

        val t1 = System.currentTimeMillis()
        val s = np.resolve("dQw4w9WgXcQ", AudioQuality.BEST)
        println("RESOLVE: ${s.ext} ${s.mimeType} ${s.bitrate}bps len=${s.contentLength} title='${s.title}' by ${s.channelName} in ${System.currentTimeMillis() - t1}ms; headers=${s.headers.keys}")
        assertTrue(s.url.startsWith("https://"))

        val dir = File(System.getProperty("java.io.tmpdir"), "ytlisten-smoke-${System.nanoTime()}").apply { mkdirs() }
        try {
            val t2 = System.currentTimeMillis()
            // 1 MB chunks to exercise ranged requests; interrupt after the first chunk, truncate mid-chunk, then resume.
            val part = File(dir, "a.part")
            val meta = File(dir, "a.part.json")
            val dl = ChunkedDownloader(chunkSize = 1L * 1024 * 1024)
            runCatching {
                kotlinx.coroutines.withTimeout(60_000) {
                    dl.download(s, part, meta) { p -> if (p > 0.3f) throw java.io.InterruptedIOException("simulated interruption") }
                }
            }
            java.io.RandomAccessFile(part, "rw").use { it.setLength(it.length() - 12345) }
            println("PARTIAL: ${part.length()} bytes kept, resuming")
            var calls = 0
            val size = dl.download(s, part, meta) { calls++ }
            val head = File(dir, "a.part").inputStream().use { it.readNBytes(12) }
            println("DOWNLOAD (resumed, $calls progress callbacks): $size bytes in ${System.currentTimeMillis() - t2}ms; magic=${head.joinToString(" ") { "%02x".format(it) }}")
            if (s.contentLength > 0) assertEquals(s.contentLength, size)
            // Byte-compare against a fresh single-pass download.
            val ref = File(dir, "b.part")
            ChunkedDownloader().download(s, ref, File(dir, "b.part.json")) { }
            assertTrue("resumed file differs from fresh download", part.readBytes().contentEquals(ref.readBytes()))
            println("VERIFY: resumed download is byte-identical to a fresh download")
            val isMp4 = String(head, 4, 4, Charsets.ISO_8859_1) == "ftyp"
            val isWebm = head[0] == 0x1a.toByte() && head[1] == 0x45.toByte()
            assertTrue("unexpected container", isMp4 || isWebm)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun youtubeLivestreamsListPlayAndDownload() = runBlocking {
        live()
        val np = NewPipeBackend()
        // A channel that is often live, with plenty of past streams.
        val nsf = "UCSUu1lih2RifWkKtDOJdsBA"
        val page = np.channelLivestreams(nsf, null)
        val items = page.items + (page.nextPage?.let { np.channelLivestreams(nsf, it).items } ?: emptyList())
        println("STREAMS: ${page.items.size} + ${items.size - page.items.size}, live: ${items.count { it.isLive }}")
        items.take(8).forEach { println("STREAMS:   ${it.id} ${it.durationSec}s live=${it.isLive} ${it.uploadedText} \"${it.title}\"") }
        assertTrue(items.size > page.items.size)
        assertTrue(items.all { it.isLive || it.durationSec > 0 })

        val past = items.first { !it.isLive && it.durationSec in 60..20_000 }
        val recording = np.resolve(past.id, AudioQuality.DATA_SAVER)
        println("STREAMS: past ${past.id} ${recording.ext} ${recording.contentLength} bytes hls=${recording.isHls}")
        assertTrue(!recording.isLive && recording.durationSec > 0)
        val head = Http.client.newCall(okhttp3.Request.Builder().url(recording.url).apply { recording.headers.forEach { (k, v) -> header(k, v) } }.header("Range", "bytes=0-999").build()).await().use { it.code }
        assertEquals(206, head)

        // Always on.
        val radio = np.channelLivestreams("UCSJ4gkVC6NrvII8umztf0Ow", null).items.first { it.isLive }
        val onAir = np.resolve(radio.id, AudioQuality.BEST)
        println("STREAMS: live ${radio.id} ${onAir.bitrate}bps live=${onAir.isLive} hls=${onAir.isHls} \"${onAir.title}\"")
        assertTrue(onAir.isLive && onAir.isHls && onAir.durationSec == -1L)
        val dir = kotlin.io.path.createTempDirectory("ytlisten-live").toFile()
        try {
            val saved = runCatching { dev.ytlisten.download.HlsDownloader().join(onAir, File(dir, "a")) {} }
            assertTrue("${saved.exceptionOrNull()}", saved.exceptionOrNull() is StillLiveException)
        } finally {
            dir.deleteRecursively()
        }
        // One without a Live tab.
        val none = np.channelLivestreams("UCuAXFkgsw1L7xaCfnd5JJOw", null)
        println("STREAMS: Rick Astley ${none.items.size}")
    }

    @Test fun probeApiInstances() = runBlocking {
        live()
        // Informational: which public Piped / Invidious instances currently answer stream requests.
        val piped = listOf("https://pipedapi.kavin.rocks", "https://pipedapi.adminforge.de", "https://api.piped.private.coffee", "https://pipedapi.leptons.xyz")
        val inv = listOf("https://inv.nadeko.net", "https://invidious.nerdvpn.de", "https://yewtu.be", "https://invidious.f5.si")
        for (b in piped) println("PIPED $b: " + runCatching { Http.apiClient.getJson("$b/streams/dQw4w9WgXcQ").obj()?.arrAt("audioStreams")?.size?.let { "$it audio streams" } ?: "no audioStreams" }.getOrElse { ErrorText.short(it) })
        for (b in inv) println("INVIDIOUS $b: " + runCatching { Http.apiClient.getJson("$b/api/v1/videos/dQw4w9WgXcQ?local=true").obj()?.arrAt("adaptiveFormats")?.size?.let { "$it formats" } ?: "no formats" }.getOrElse { ErrorText.short(it) })
    }

    @Test fun xAccountsListResolveAndDownload() = runBlocking {
        live()
        val x = XClient()
        val backend = XBackend(x)
        // An account that posts both videos and livestreams.
        val first = x.channel("SpaceX")
        println("X: ${first.channel}")
        var page = first.videos
        val items = page.items.toMutableList()
        repeat(2) {
            page = x.videos("SpaceX", page.nextPage as? XClient.Cursor ?: return@repeat)
            items += page.items
        }
        items.forEach { println("X:   ${it.id} ${it.durationSec}s live=${it.isLive} ${it.uploadedText} \"${it.title}\"") }
        assertTrue(items.isNotEmpty())

        val video = items.first { !dev.ytlisten.core.XId.isLivestream(it.id) }
        val stream = backend.resolve(video.id, AudioQuality.BEST)
        println("X VIDEO: ${stream.bitrate}bps ${stream.url.substringBefore('?')}")
        val out = File.createTempFile("ytlisten-x", ".part")
        try {
            dev.ytlisten.download.HlsDownloader().join(stream, out) {}
            println("X VIDEO: ${out.length()} bytes for ${video.durationSec}s")
            assertTrue(out.length() > video.durationSec * 2_000)
        } finally {
            out.delete()
        }

        val replay = items.firstOrNull { dev.ytlisten.core.XId.isLivestream(it.id) && !it.isLive } ?: return@runBlocking println("X: no replay listed")
        val s = backend.resolve(replay.id, AudioQuality.BEST)
        val playlist = Http.client.newCall(okhttp3.Request.Builder().url(s.url).build()).await().use { checkNotNull(it.body).string() }
        val segments = dev.ytlisten.download.HlsPlaylist.parse(s.url, playlist)
        println("X REPLAY: ${replay.durationSec}s in ${segments.size} segments")
        val segment = Http.client.newCall(okhttp3.Request.Builder().url(segments[segments.size / 2]).build()).await().use { checkNotNull(it.body).bytes() }
        var kept = 0
        with(dev.ytlisten.download.TransportStreamAudio { _, _, n -> kept += n }) { feed(segment, segment.size); finish() }
        println("X REPLAY: kept $kept of ${segment.size} bytes")
        assertTrue(kept in 1 until segment.size)
    }
}
