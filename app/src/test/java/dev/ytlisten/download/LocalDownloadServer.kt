package dev.ytlisten.download

import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/** Loopback fixture. Each connection receives one HTTP response and closes. */
internal class LocalDownloadServer : Closeable {
    private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    val url = "http://127.0.0.1:${server.localPort}"

    fun serve(reply: (List<String>) -> Pair<String, ByteArray>) = thread(isDaemon = true) {
        while (!server.isClosed) {
            try {
                server.accept().use { socket ->
                    val lines = generateSequence(socket.getInputStream().bufferedReader()::readLine)
                        .takeWhile { it.isNotEmpty() }.toList()
                    if (lines.isEmpty()) return@use
                    val (head, body) = reply(lines)
                    socket.getOutputStream().run {
                        write("HTTP/1.1 $head\r\nConnection: close\r\n\r\n".toByteArray())
                        write(body)
                        flush()
                    }
                }
            } catch (_: IOException) {
                // Closing the fixture or cancelling a pending request closes its socket.
            }
        }
    }

    override fun close() = server.close()
}
