package dev.ytlisten.download

import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/** Loopback fixture. Each connection receives one HTTP response and closes. */
internal class LocalDownloadServer : Closeable {
    private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    val url = "http://127.0.0.1:${server.localPort}"

    fun serve(reply: (List<String>) -> Pair<String, ByteArray>) = serveRaw { lines, output ->
        val (head, body) = reply(lines)
        output.write("HTTP/1.1 $head\r\nConnection: close\r\n\r\n".toByteArray())
        output.write(body)
        output.flush()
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
