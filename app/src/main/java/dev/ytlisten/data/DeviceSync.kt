package dev.ytlisten.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID

/** One installation owns one counter component. File backups and Android device transfers exclude this ID. */
@Synchronized
internal fun syncWriterId(engine: Engine): String {
    val directory = identityDirectory(engine.app)
    val file = File(directory, "sync-writer")
    if (file.isFile && file.length() == 36L) {
        file.readText().takeIf(SYNC_UUID::matches)?.let { return it }
    }
    val writer = UUID.randomUUID().toString()
    directory.mkdirs()
    val temp = File.createTempFile("writer", ".tmp", directory)
    try {
        FileOutputStream(temp).use {
            it.write(writer.toByteArray())
            it.fd.sync()
        }
        java.nio.file.Files.move(temp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    } finally {
        temp.delete()
    }
    return writer
}

/** Network selection is separate from the wire format. A network binding must never be accepted from a peer. */
internal class LanLink(
    val address: Inet4Address,
    val prefixLength: Int,
    val label: String,
    val bindClient: (Socket) -> Unit = { it.bind(InetSocketAddress(address, 0)) },
)

internal fun sameSubnet(local: Inet4Address, prefix: Int, remote: Inet4Address): Boolean {
    if (prefix !in 1..31 || local == remote || remote.isAnyLocalAddress || remote.isLoopbackAddress ||
        remote.isMulticastAddress || (remote.address[0].toInt() and 255) !in 1..223
    ) return false
    fun number(address: Inet4Address) = address.address.fold(0) { n, b -> (n shl 8) or (b.toInt() and 255) }
    val mask = -1 shl (32 - prefix)
    val target = number(remote)
    return (target and mask) == (number(local) and mask) &&
        (prefix == 31 || (target and mask.inv()) !in listOf(0, mask.inv()))
}

internal fun selectLink(links: List<LanLink>, hostAddress: String?, remote: Inet4Address?): LanLink? {
    if (remote == null) return links.firstOrNull { hostAddress == null || hostAddress == it.address.hostAddress }
    if (links.any { remote == it.address }) return null
    return links.filter { sameSubnet(it.address, it.prefixLength, remote) }.maxByOrNull { it.prefixLength }
}

/** Closing a socket interrupts accept, read and write even when the I/O thread is blocked. */
internal class PairingSockets : Closeable {
    private var closed = false
    private val sockets = mutableListOf<Closeable>()

    @Synchronized fun <T : Closeable> own(socket: T): T {
        if (closed) {
            socket.close()
            throw CancellationException()
        }
        sockets.add(socket)
        return socket
    }

    @Synchronized override fun close() {
        closed = true
        sockets.forEach { runCatching { it.close() } }
        sockets.clear()
    }
}

private const val INTERRUPTED = "Sync was interrupted. Keep both devices on this network and try again with a new code."
private const val UNREACHABLE = "Couldn’t reach the other device. Check that both devices are on the same local network, the code is still open and the firewall allows Listen."

/** One foreground exchange from PR 14. The UI owns the coroutine and the code never leaves memory. */
internal suspend fun pairDevices(
    engine: Engine,
    scanned: String?,
    hostAddress: String?,
    showCode: (String?) -> Unit,
    links: () -> List<LanLink> = { availableSyncLinks(engine.app) },
    scanTimeoutMs: Int = 120_000,
): String? {
    val target = if (scanned == null) null else try {
        Pairing.parse(scanned)
    } catch (_: IllegalArgumentException) {
        return "That isn’t a Listen sync code. Open Device sync on your other device."
    }
    val sockets = PairingSockets()
    var connected = false
    return try {
        coroutineScope {
            val guard = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally { sockets.close() }
            }
            try {
                val link = withContext(Dispatchers.IO) { selectLink(links(), hostAddress, target?.address) }
                    ?: return@coroutineScope if (target != null) UNREACHABLE
                    else "Connect to a Wi-Fi or Ethernet network with IPv4, then try again."
                val pairing: Pairing
                val socket: Socket
                if (target == null) {
                    val server = withContext(Dispatchers.IO) {
                        sockets.own(ServerSocket(0, 1, link.address)).apply { soTimeout = scanTimeoutMs }
                    }
                    pairing = Pairing(link.address, server.localPort)
                    showCode(pairing.code())
                    socket = withContext(Dispatchers.IO) { sockets.own(server.accept()) }
                    server.close()
                    showCode(null)
                    if (!sameSubnet(link.address, link.prefixLength, socket.inetAddress as Inet4Address)) {
                        return@coroutineScope UNREACHABLE
                    }
                } else {
                    pairing = target
                    socket = sockets.own(Socket())
                    withContext(Dispatchers.IO) {
                        link.bindClient(socket)
                        socket.connect(InetSocketAddress(target.address, target.port), 10_000)
                    }
                }
                connected = true
                // A scan at the end of the code's lifetime gets the full transfer budget.
                val finished = withTimeoutOrNull(150_000) {
                    val interrupt = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                        try { awaitCancellation() } finally { sockets.close() }
                    }
                    try {
                        withContext(Dispatchers.IO) {
                            socket.soTimeout = 30_000
                            ensureActive()
                            val store = SyncStorage(engine)
                            SyncProtocol(socket, pairing.secret).exchange(target == null, store::snapshot, store::receive)
                        }
                        true
                    } finally {
                        interrupt.cancel()
                    }
                }
                if (finished == true) null else INTERRUPTED
            } finally {
                sockets.close()
                guard.cancel()
                showCode(null)
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: SyncSizeException) {
        "These libraries are too large for device sync. Use a library backup to transfer saved tracks and playlists."
    } catch (_: SyncClockException) {
        "Check the date and time on both devices, then show a new code."
    } catch (_: IllegalArgumentException) {
        "The sync data is invalid. Make sure both devices have the latest Listen."
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        when {
            connected -> INTERRUPTED
            target != null -> UNREACHABLE
            else -> "Couldn’t pair. Show a new code and scan it within two minutes."
        }
    }
}
