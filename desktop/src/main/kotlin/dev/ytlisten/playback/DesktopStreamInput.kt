package dev.ytlisten.playback

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.ytlisten.extract.ErrorText
import dev.ytlisten.extract.ResolvedStream
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** One capability URL for FFmpeg. Signed upstream URLs and request headers stay in this process. */
internal class DesktopStreamInput(stream: ResolvedStream, private val live: DesktopLiveWindow? = null) : Closeable {
    private val hls = stream.isHls
    private val upstream = stream.url.toHttpUrlOrNull()?.takeIf(HttpUrl::hasNoUserInfo)
        ?: throw IOException("Invalid stream address")
    private val headers = stream.headers.filter { (name, value) ->
        name.lowercase() in STREAM_HEADERS && value.all { it in ' '..'~' }
    }
    private val prefix = "/${UUID.randomUUID()}/"
    private val routes = DesktopStreamRoutes(prefix, stream.ext)
    private val initial = routes.add(upstream, stream.isHls)
    private val lock = Any()
    private val calls = mutableSetOf<Call>()
    private var closed = false

    @Volatile var incomplete = false
        private set
    @Volatile var networkFailure = false
        private set
    @Volatile var rejected = false
        private set

    private val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 4)
    private val workers = Executors.newFixedThreadPool(4) { Thread(it, "listen-stream").apply { isDaemon = true } }
    val url = "http://127.0.0.1:${server.address.port}$initial"

    init {
        try {
            server.executor = workers
            server.createContext(prefix, ::handle)
            server.start()
        } catch (failure: Exception) {
            close()
            throw failure
        }
    }

    private fun handle(exchange: HttpExchange) {
        try {
            val route = routes[exchange.requestURI.rawPath]
            if (exchange.requestMethod != "GET" || route == null) {
                exchange.sendResponseHeaders(404, -1)
                return
            }
            forward(exchange, route)
        } catch (_: DecoderDisconnected) {
            // FFmpeg can abandon a perfectly good byte range while probing or seeking.
        } catch (e: Exception) {
            // Includes truncated chunked bodies. Never finish a partial upstream response with
            // an apparently successful final chunk or let FFmpeg skip ahead to a later HLS part.
            abort(network = ErrorText.isNetwork(e) || e is java.net.ProtocolException || e is java.io.EOFException)
        } finally {
            runCatching { exchange.close() }
        }
    }

    private fun abort(network: Boolean, denied: Boolean = false) {
        synchronized(lock) {
            if (closed || incomplete) return
            networkFailure = network
            rejected = denied
            incomplete = true
        }
        close()
    }

    private class DecoderDisconnected : IOException()

    private inline fun downstream(write: () -> Unit) {
        try { write() } catch (_: IOException) { throw DecoderDisconnected() }
    }

    private fun forward(exchange: HttpExchange, route: DesktopStreamRoutes.Route) {
        var target = route.url
        repeat(8) {
            val request = Request.Builder().url(target)
            // A livestream's playlist is fetched every few seconds, and is a hundred times smaller compressed.
            if (!route.playlist) request.header("Accept-Encoding", "identity")
            for ((key, value) in headers) {
                if (key.equals("User-Agent", true) || upstream.sameOrigin(target)) request.header(key, value)
            }
            if (!route.playlist) exchange.requestHeaders.getFirst("Range")?.let { request.header("Range", it) }
            val call = client.newCall(request.build())
            synchronized(lock) {
                if (closed) return
                calls.add(call)
            }
            try {
                call.execute().use { response ->
                    if (response.code in REDIRECTS) {
                        target = response.header("Location")?.let(target::resolve)
                            ?.takeIf { it.hasNoUserInfo() && (!target.isHttps || it.isHttps) }
                            ?: throw IOException("Invalid stream redirect")
                    } else {
                        respond(exchange, route, response)
                        return
                    }
                }
            } finally {
                synchronized(lock) { calls.remove(call) }
            }
        }
        throw IOException("Too many stream redirects")
    }

    private fun respond(exchange: HttpExchange, route: DesktopStreamRoutes.Route, response: Response) {
        val body = response.body
        if (!response.isSuccessful || body == null) {
            // Some formats probe exactly past the end of a progressive resource.
            if (response.code == 416 && !hls && exchange.requestHeaders.containsKey("Range")) {
                downstream { exchange.sendResponseHeaders(416, -1) }
            } else {
                abort(network = response.code >= 500 || response.code in setOf(408, 429), denied = response.code in REJECTIONS)
            }
            return
        }
        if (route.playlist) {
            val text = body.byteStream().readNBytes(MAX_MANIFEST_BYTES + 1)
            if (text.size > MAX_MANIFEST_BYTES) throw IOException("Stream playlist is too large")
            val playlist = text.toString(Charsets.UTF_8).let { live?.trim(it) ?: it }
            val rewritten = routes.rewrite(playlist, response.request.url).toByteArray()
            exchange.responseHeaders.set("Content-Type", "application/vnd.apple.mpegurl")
            downstream {
                exchange.sendResponseHeaders(200, rewritten.size.toLong())
                exchange.responseBody.write(rewritten)
            }
        } else {
            for (header in RESPONSE_HEADERS) {
                response.header(header)?.let { exchange.responseHeaders.set(header, it) }
            }
            val length = body.contentLength()
            downstream {
                exchange.sendResponseHeaders(response.code, when {
                    length < 0 -> 0 // chunked
                    length == 0L -> -1 // empty
                    else -> length
                })
            }
            val source = body.byteStream()
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val count = source.read(buffer)
                if (count == -1) break
                downstream { exchange.responseBody.write(buffer, 0, count) }
            }
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            calls.forEach(Call::cancel)
        }
        server.stop(0)
        workers.shutdownNow()
    }

    private companion object {
        val client = OkHttpClient.Builder()
            .followRedirects(false)
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
        val REDIRECTS = setOf(301, 302, 303, 307, 308)
        val REJECTIONS = setOf(401, 403, 404, 410)
        val STREAM_HEADERS = setOf("user-agent", "origin", "referer", "authorization", "cookie")
        val RESPONSE_HEADERS = listOf("Content-Type", "Content-Range", "Accept-Ranges")
        /** A day-long livestream on X lists some 40,000 segments, in over 4 MB. */
        const val MAX_MANIFEST_BYTES = 16 * 1024 * 1024
    }
}

private fun HttpUrl.hasNoUserInfo() = username.isEmpty() && password.isEmpty()

private fun HttpUrl.sameOrigin(other: HttpUrl) = scheme == other.scheme && host == other.host && port == other.port

/** Keep only the HLS tags used by the decoder, and replace every resource URL with a local route. */
internal class DesktopStreamRoutes(private val prefix: String, extensionHint: String = "ts") {
    data class Route(val url: HttpUrl, val playlist: Boolean, val key: Boolean)

    private val defaultExtension = extensionHint.takeIf { it in SEGMENT_EXTENSIONS } ?: "ts"
    private val routes = LinkedHashMap<String, Route>(16, 0.75f, true)
    private val paths = mutableMapOf<Route, String>()
    private var next = 0L

    @Synchronized
    operator fun get(path: String): Route? = routes[path]

    @Synchronized
    fun add(url: HttpUrl, playlist: Boolean, key: Boolean = false): String {
        val route = Route(url, playlist, key)
        paths[route]?.let {
            routes[it] // keep frequently refreshed resources
            return it
        }
        if (routes.size >= MAX_ROUTES) {
            val eldest = routes.entries.iterator()
            paths.remove(eldest.next().value)
            eldest.remove()
        }
        val suffix = when {
            playlist -> "m3u8"
            key -> "key"
            else -> url.encodedPath.substringAfterLast('.', "").lowercase()
                .takeIf { it in SEGMENT_EXTENSIONS } ?: defaultExtension
        }
        val path = "$prefix${++next}.$suffix"
        routes[path] = route
        paths[route] = path
        return path
    }

    fun rewrite(text: String, base: HttpUrl): String {
        val lines = text.lineSequence().map(String::trim).iterator()
        if (!lines.hasNext() || lines.next() != "#EXTM3U") throw IOException("Invalid stream playlist")
        return buildString {
            appendLine("#EXTM3U")
            var variant = false
            for (line in lines) {
                if (line.isEmpty()) continue
                if (!line.startsWith("#")) {
                    appendLine(replaceUrl(base, line, variant))
                    variant = false
                    continue
                }
                val tag = line.substringBefore(':')
                when (tag) {
                    "#EXT-X-STREAM-INF" -> {
                        variant = true
                        appendLine(rewriteAttributes(line, tag, base))
                    }
                    in URI_TAGS -> appendLine(rewriteAttributes(line, tag, base))
                    in MEDIA_TAGS -> appendLine(line)
                }
            }
        }
    }

    private fun rewriteAttributes(line: String, tag: String, base: HttpUrl): String {
        val list = line.substringAfter(':', "")
        if (list.isEmpty()) throw IOException("Invalid stream playlist tag")
        var offset = 0
        val seen = mutableSetOf<String>()
        val attributes = mutableListOf<String>()
        while (offset in list.indices) {
            val match = ATTRIBUTE.matchAt(list, offset) ?: throw IOException("Invalid stream playlist attribute")
            val key = match.groupValues[1]
            val value = match.groupValues[2]
            if (!seen.add(key)) throw IOException("Repeated stream playlist attribute")
            // FFmpeg accepts unquoted values as well as the quoted form required by HLS.
            val output = if (key == "URI") {
                val path = replaceUrl(
                    base, value.removeSurrounding("\""),
                    playlist = tag == "#EXT-X-MEDIA" || tag == "#EXT-X-I-FRAME-STREAM-INF" || tag == "#EXT-X-STREAM-INF",
                    key = tag == "#EXT-X-KEY" || tag == "#EXT-X-SESSION-KEY",
                )
                "\"$path\""
            } else {
                value
            }
            attributes.add("$key=$output")
            offset = match.range.last + 1
            if (offset == list.length) break
            if (list[offset++] != ',' || offset == list.length) throw IOException("Invalid stream playlist attribute")
        }
        return "$tag:${attributes.joinToString(",")}"
    }

    private fun replaceUrl(base: HttpUrl, source: String, playlist: Boolean, key: Boolean = false): String {
        val url = base.resolve(source)?.takeIf { it.hasNoUserInfo() && (!base.isHttps || it.isHttps) }
            ?: throw IOException("Invalid stream playlist resource")
        return add(url, playlist || url.encodedPath.endsWith(".m3u8", ignoreCase = true), key)
    }

    private companion object {
        const val MAX_ROUTES = 65_536
        val ATTRIBUTE = Regex("""([A-Z0-9-]+)=("[^"]*"|[^,"\s]+)""")
        val SEGMENT_EXTENSIONS = setOf(
            "ts", "aac", "ac3", "ec3", "eac3", "mp3", "mp4", "m4a", "m4s", "cmfa", "fmp4", "flac", "ogg", "oga", "wav",
        )
        val URI_TAGS = setOf("#EXT-X-KEY", "#EXT-X-SESSION-KEY", "#EXT-X-MAP", "#EXT-X-MEDIA", "#EXT-X-I-FRAME-STREAM-INF")
        val MEDIA_TAGS = setOf(
            "#EXTINF", "#EXT-X-VERSION", "#EXT-X-TARGETDURATION", "#EXT-X-MEDIA-SEQUENCE",
            "#EXT-X-DISCONTINUITY-SEQUENCE", "#EXT-X-BYTERANGE", "#EXT-X-DISCONTINUITY",
            "#EXT-X-ENDLIST", "#EXT-X-PLAYLIST-TYPE", "#EXT-X-INDEPENDENT-SEGMENTS", "#EXT-X-GAP",
            "#EXT-X-START", "#EXT-X-PROGRAM-DATE-TIME",
        )
    }
}
