package dev.ytlisten.download

import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Loopback fixture. Each connection receives one HTTP response and closes. */
internal class LocalDownloadServer : Closeable {
    private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    val url = "http://127.0.0.1:${server.localPort}"

    fun serve(reply: (List<String>) -> Pair<String, ByteArray>) = serveRaw { lines, output ->
        val (head, body) = reply(lines)
        output.writeResponse(head, body)
    }

    fun serveWithStalledBody(
        path: String,
        prefix: ByteArray,
        release: CountDownLatch,
        extraHeaders: String = "",
        reply: (List<String>) -> Pair<String, ByteArray>,
    ) {
        var stalled = false
        serveRaw { lines, output ->
            if (!stalled && lines.first().split(' ')[1] == path) {
                stalled = true
                output.writeResponse("200 OK\r\nContent-Length: ${prefix.size + 1}$extraHeaders", prefix)
                release.await(15, TimeUnit.SECONDS)
            } else {
                val (head, body) = reply(lines)
                output.writeResponse(head, body)
            }
        }
    }

    private fun OutputStream.writeResponse(head: String, body: ByteArray) {
        write("HTTP/1.1 $head\r\nConnection: close\r\n\r\n".toByteArray())
        write(body)
        flush()
    }

    fun serveRaw(reply: (List<String>, OutputStream) -> Unit) = thread(isDaemon = true) {
        while (!server.isClosed) {
            try {
                server.accept().use { socket ->
                    val lines = generateSequence(socket.getInputStream().bufferedReader()::readLine)
                        .takeWhile { it.isNotEmpty() }.toList()
                    if (lines.isEmpty()) return@use
                    reply(lines, socket.getOutputStream())
                }
            } catch (_: IOException) {
                // Closing the fixture or cancelling a pending request closes its socket.
            }
        }
    }

    override fun close() = server.close()
}
