package dev.ytlisten.data

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException

class SyncProtocolTest {
    private fun address(ip: String) = InetAddress.getByName(ip) as Inet4Address
    private val pairing = Pairing(address("192.168.2.4"), 33001)
    private val hostData = SyncState(listOf(BackupTrack("abcdefghijk", "private host song")),
        emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
    private val scanData = hostData.copy(tracks = listOf(BackupTrack("nd.song", "private scanner song")))

    @Test fun scannerReadsActualQrPixels() {
        val modules = QRCodeWriter().encode(pairing.code(), BarcodeFormat.QR_CODE, 1, 1)
        val side = modules.width * 6
        val pixels = IntArray(side * side) { i ->
            if (modules[i % side / 6, i / side / 6]) 0 else 0xffffff
        }
        val bitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(side, side, pixels)))
        assertEquals(pairing.code(), Pairing.parse(QRCodeReader().decode(bitmap).text).code())
    }

    @Test fun canonicalCodesAndLocalPeersOnly() {
        val decoded = Pairing.parse(pairing.code())
        assertEquals(pairing.address, decoded.address)
        assertEquals(pairing.port, decoded.port)
        assertArrayEquals(pairing.secret, decoded.secret)
        assertNotEquals(pairing.code(), Pairing(pairing.address, pairing.port).code())
        for (bad in listOf("listen:2:", "listen:1:localhost", "https://listen.example", pairing.code() + "=",
            pairing.code().dropLast(3), pairing.code().replace("33001", "80"),
            pairing.code().replace("192.168.2.4", "127.0.0.1"), pairing.code().replace("192.168.2.4", "999.1.1.1"))) {
            assertThrows(IllegalArgumentException::class.java) { Pairing.parse(bad) }
        }
        assertTrue(sameSubnet(pairing.address, 24, address("192.168.2.55")))
        assertFalse(sameSubnet(pairing.address, 24, address("192.168.2.255")))
        assertFalse(sameSubnet(pairing.address, 24, address("192.168.2.0")))
        assertFalse(sameSubnet(pairing.address, 24, pairing.address))
        assertFalse(sameSubnet(pairing.address, 24, address("192.168.3.55")))
        assertFalse(sameSubnet(pairing.address, 0, address("10.1.1.1")))
    }

    private var receivedByHost: SyncState? = null
    private var receivedByScanner: SyncState? = null
    private val wire = ByteArrayOutputStream()

    /** Exercise both halves over TCP, optionally corrupting the scanner's outgoing bytes. */
    private fun transfer(
        key: ByteArray = pairing.secret,
        alter: (Int, ByteArray) -> ByteArray = { _, bytes -> bytes },
    ) = runBlocking {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            server.soTimeout = 4000
            val host = async(Dispatchers.IO) {
                runCatching {
                    server.accept().use { socket ->
                        socket.soTimeout = 4000
                        SyncProtocol(socket, pairing.secret).exchange(true, { hostData }, { receivedByHost = it })
                    }
                }
            }
            val scanner = runCatching {
                Socket(server.inetAddress, server.localPort).use { socket ->
                    socket.soTimeout = 4000
                    val wrapped = object : Socket() {
                        override fun getInputStream() = socket.getInputStream()
                        override fun getOutputStream() = object : OutputStream() {
                            override fun write(b: Int) = write(byteArrayOf(b.toByte()))
                            override fun write(b: ByteArray, off: Int, len: Int) {
                                val changed = alter(wire.size(), b.copyOfRange(off, off + len))
                                wire.write(changed)
                                socket.getOutputStream().write(changed)
                            }
                        }
                    }
                    SyncProtocol(wrapped, key).exchange(false, { scanData }, { receivedByScanner = it })
                }
            }
            host.await() to scanner
        }
    }

    @Test fun authenticatedBidirectionalTransfer() {
        val (host, scanner) = transfer()
        host.getOrThrow()
        scanner.getOrThrow()
        assertEquals(hostData, receivedByScanner)
        assertEquals(scanData, receivedByHost)
        assertFalse(wire.toString("ISO-8859-1").contains("private scanner song"))
    }

    @Test fun wrongSecretReleasesNoData() {
        val (host, scanner) = transfer(ByteArray(32))
        assertTrue(host.isFailure && scanner.isFailure)
        assertEquals(64, wire.size()) // only the challenge and empty proof
        assertNull(receivedByHost)
        assertNull(receivedByScanner)
    }

    @Test fun proofFromAnotherHandshakeCannotBeReused() {
        transfer().first.getOrThrow()
        val first = wire.toByteArray()
        wire.reset()
        receivedByHost = null
        receivedByScanner = null
        val (host, scanner) = transfer { offset, bytes ->
            if (offset < 64) first.copyOfRange(offset, offset + bytes.size) else bytes
        }
        assertTrue(host.isFailure && scanner.isFailure)
        assertNull(receivedByHost)
        assertNull(receivedByScanner)
    }

    @Test fun tamperedDataNeverApplied() {
        val (host, scanner) = transfer { offset, bytes ->
            if (offset == 80) bytes[0] = (bytes[0].toInt() xor 1).toByte()
            bytes
        }
        assertTrue(host.isFailure && scanner.isFailure)
        assertNull(receivedByHost)
        assertNull(receivedByScanner)
    }

    @Test fun oversizedFrameRejectedBeforeAllocation() {
        val (host, _) = transfer { offset, bytes ->
            if (offset == 64) ByteArrayOutputStream().also { DataOutputStream(it).writeInt(Int.MAX_VALUE) }.toByteArray() else bytes
        }
        assertTrue(host.exceptionOrNull() is IllegalArgumentException)
        assertNull(receivedByHost)
    }

    @Test fun interruptedCommitIsSafeToRepeat() {
        val (host, scanner) = transfer { offset, bytes ->
            if (offset > 80) throw SocketException("disconnected before receipt")
            bytes
        }
        assertTrue(host.isFailure && scanner.isFailure)
        assertNull(receivedByHost)
        assertEquals(hostData, receivedByScanner)
        val alreadyApplied = scanData.merge(receivedByScanner!!)
        transfer().first.getOrThrow()
        assertEquals(alreadyApplied, alreadyApplied.merge(receivedByScanner!!))
    }

    @Test fun leavingSheetClosesListenerAndEvenRacingConnections() {
        val sockets = PairingSockets()
        val listener = sockets.own(ServerSocket(0, 1, InetAddress.getLoopbackAddress()))
        sockets.close()
        assertTrue(listener.isClosed)
        val late = Socket()
        assertThrows(java.util.concurrent.CancellationException::class.java) { sockets.own(late) }
        assertTrue(late.isClosed)
    }
}
