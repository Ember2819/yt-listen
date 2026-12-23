package dev.ytlisten.data

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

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
    }
}

internal fun sameSubnet(local: Inet4Address, prefix: Int, remote: Inet4Address): Boolean {
    if (prefix !in 1..31 || local == remote) return false
    fun number(address: Inet4Address) = address.address.fold(0) { n, b -> (n shl 8) or (b.toInt() and 255) }
    val mask = -1 shl (32 - prefix)
    val target = number(remote)
    return (target and mask) == (number(local) and mask) &&
        (prefix == 31 || (target and mask.inv()) !in listOf(0, mask.inv()))
}

/** Returns a user-facing error or null on success. Call from the foreground sheet only. */
internal suspend fun pairDevices(engine: Engine, scanned: String?, showCode: (String?) -> Unit): String? {
    val interrupted = "Sync was interrupted. Keep both devices on the same Wi-Fi and try again with a new code."
    val unreachable = "Couldn’t reach the other device. Check that both are on the same Wi-Fi and the code is still open."
    var problem: String? = null
    val finished = withTimeoutOrNull(150_000) {
        coroutineScope {
            val sockets = PairingSockets()
            val guard = launch(start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally { sockets.close() }
            }
            var connected = false
            try {
                withContext(Dispatchers.IO) {
                    val cm = engine.app.getSystemService(ConnectivityManager::class.java)!!
                    @Suppress("DEPRECATION")
                    val wifi = cm.allNetworks.firstOrNull {
                        cm.getNetworkCapabilities(it)?.run {
                            hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                                hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                        } == true
                    }
                    val link = wifi?.let { cm.getLinkProperties(it) }?.linkAddresses?.firstOrNull { it.address is Inet4Address }
                    if (wifi == null || link == null) {
                        problem = "Connect both devices to the same Wi-Fi network with IPv4, then try again."
                        return@withContext
                    }
                    val ip = link.address as Inet4Address
                    val pairing: Pairing
                    val socket: Socket
                    if (scanned == null) {
                        val server = sockets.own(ServerSocket(0, 1, ip))
                        server.soTimeout = 120_000
                        pairing = Pairing(ip, server.localPort)
                        withContext(Dispatchers.Main) { showCode(pairing.code()) }
                        socket = sockets.own(server.accept())
                        server.close()
                        withContext(Dispatchers.Main) { showCode(null) }
                        require(sameSubnet(ip, link.prefixLength, socket.inetAddress as Inet4Address))
                    } else {
                        pairing = try { Pairing.parse(scanned) } catch (_: IllegalArgumentException) {
                            problem = "That isn’t a Listen sync code. Open Device sync on your other device."
                            return@withContext
                        }
                        if (!sameSubnet(ip, link.prefixLength, pairing.address)) {
                            problem = unreachable
                            return@withContext
                        }
                        socket = sockets.own(Socket())
                        wifi.bindSocket(socket)
                        socket.connect(InetSocketAddress(pairing.address, pairing.port), 10_000)
                    }
                    connected = true
                    socket.soTimeout = 30_000
                    ensureActive()
                    val store = SyncStorage(engine)
                    SyncProtocol(socket, pairing.secret).exchange(scanned == null, store::snapshot, store::receive)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: IllegalArgumentException) {
                problem = "The sync data is invalid or too large. Make sure both devices have the latest Listen."
            } catch (_: Exception) {
                problem = when {
                    connected -> interrupted
                    scanned != null -> unreachable
                    else -> "Couldn’t pair. Show a new code and scan it within two minutes."
                }
            } finally {
                sockets.close()
                guard.cancel()
            }
        }
        true
    }
    return if (finished == true) problem else interrupted
}
