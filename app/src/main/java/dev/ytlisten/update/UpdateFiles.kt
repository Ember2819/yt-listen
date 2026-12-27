package dev.ytlisten.update

import dev.ytlisten.core.AppUpdate
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.security.MessageDigest

/** Repository, ABI and asset replacements can differ even for the same version and file size. */
internal fun AppUpdate.cacheName(): String {
    val version = versionName.substringBefore('+').take(100).replace(Regex("[^A-Za-z0-9._-]"), "_")
    val identity = "$apkUrl\u0000$apkAssetId\u0000$apkSha256"
    val key = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).toHexString()
    return "listen-$version~$key.apk"
}

internal fun cachedVersion(name: String): SemVer? {
    if (!name.startsWith("listen-") || !name.endsWith(".apk") || '~' !in name) return null
    return SemVer.parse(name.removePrefix("listen-").substringBefore('~'))
}

/** Check a cached file before reusing it, including after a trip to Android's install permission screen. */
internal suspend fun File.matchesAsset(update: AppUpdate): Boolean {
    if (!isFile || length() == 0L || (update.apkSizeBytes > 0 && length() != update.apkSizeBytes)) return false
    val expected = update.apkSha256 ?: return true
    val digest = MessageDigest.getInstance("SHA-256")
    val context = currentCoroutineContext()
    inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            context.ensureActive()
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
    }
    return digest.digest().toHexString() == expected
}
