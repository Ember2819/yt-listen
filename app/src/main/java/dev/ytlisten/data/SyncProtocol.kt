package dev.ytlisten.data

import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

private val random = SecureRandom()
private fun randomBytes(size: Int) = ByteArray(size).also(random::nextBytes)

/** Never resolve arbitrary URLs, DNS names or redirects from a barcode. */
internal class Pairing(val address: Inet4Address, val port: Int, val secret: ByteArray = randomBytes(32)) {
    fun code() = "listen:1:${address.hostAddress}:$port:${Base64.getUrlEncoder().withoutPadding().encodeToString(secret)}"

    companion object {
        fun parse(text: String): Pairing {
            require(text.length <= 100)
            val parts = text.split(':')
            require(parts.size == 5 && parts[0] == "listen" && parts[1] == "1")
            val bytes = parts[2].split('.').map { it.toInt().also { n -> require(n in 0..255) }.toByte() }
            require(bytes.size == 4)
            val ip = InetAddress.getByAddress(bytes.toByteArray()) as Inet4Address
            require(!ip.isAnyLocalAddress && !ip.isLoopbackAddress && !ip.isMulticastAddress)
            val port = parts[3].toInt()
            val key = Base64.getUrlDecoder().decode(parts[4])
            require(port in 1024..65535 && key.size == 32)
            return Pairing(ip, port, key).also { require(it.code() == text) }
        }
    }
}

/** One exchange per TCP connection. Independent frame keys bind both fresh challenges, role and phase. */
internal class SyncProtocol(socket: Socket, private val secret: ByteArray) {
    private val input = DataInputStream(socket.getInputStream())
    private val output = DataOutputStream(socket.getOutputStream())
    private lateinit var challenges: ByteArray

    suspend fun exchange(
        host: Boolean,
        snapshot: suspend () -> SyncState,
        apply: suspend (SyncState) -> Unit,
    ) {
        val local = randomBytes(32)
        output.write(local)
        val peer = ByteArray(32).also(input::readFully)
        challenges = if (host) peer + local else local + peer
        val us = if (host) "host" else "scan"
        val them = if (host) "scan" else "host"
        send("$us-proof")
        receive("$them-proof")
        // Scanner commits first. A dropped final acknowledgement is safe to retry.
        if (host) {
            val remote = SyncFormat.decode(receive("scan-data", SyncFormat.LIMIT))
            send("host-data", SyncFormat.encode(snapshot()))
            receive("scan-ok")
            apply(remote)
            send("host-ok")
        } else {
            send("scan-data", SyncFormat.encode(snapshot()))
            val remote = SyncFormat.decode(receive("host-data", SyncFormat.LIMIT))
            apply(remote)
            send("scan-ok")
            receive("host-ok")
        }
    }

    private fun cipher(label: String, mode: Int, nonce: ByteArray): Cipher {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret, "HmacSHA256"))
        mac.update(challenges)
        val key = mac.doFinal("listen/1/$label".toByteArray())
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        }
    }

    private fun send(label: String, bytes: ByteArray = byteArrayOf()) {
        val nonce = randomBytes(12)
        val ciphertext = cipher(label, Cipher.ENCRYPT_MODE, nonce).doFinal(bytes)
        output.writeInt(ciphertext.size)
        output.write(nonce)
        output.write(ciphertext)
        output.flush()
    }

    private fun receive(label: String, limit: Int = 0): ByteArray {
        val size = input.readInt()
        if (limit > 0 && size > limit + 16) throw SyncSizeException()
        require(size in 16..limit + 16)
        val nonce = ByteArray(12).also(input::readFully)
        val ciphertext = ByteArray(size).also(input::readFully)
        return cipher(label, Cipher.DECRYPT_MODE, nonce).doFinal(ciphertext)
    }
}
