package dev.ytlisten.update

import dev.ytlisten.core.AppUpdate
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.MessageDigest

class UpdateFilesTest {
    @get:Rule val folder = TemporaryFolder()
    private val data = ByteArray(145_000) { (it % 251).toByte() }
    private val sha256 = MessageDigest.getInstance("SHA-256").digest(data).toHexString()
    private val offer = AppUpdate(
        versionName = "1.11.0-rc.2+123", title = "Listen", notes = "", publishedAt = 1,
        apkUrl = "https://github.com/one/listen/releases/download/v1.11.0-rc.2/android.apk",
        apkSizeBytes = data.size.toLong(), htmlUrl = "", apkAssetId = 4321, apkSha256 = sha256,
    )

    @Test fun sameVersionAndSizeDoNotIdentifyAReleaseAsset() {
        val name = offer.cacheName()
        assertEquals(name, offer.copy(title = "New title", notes = "Updated").cacheName())
        assertNotEquals(name, offer.copy(apkUrl = offer.apkUrl.replace("/one/", "/two/")).cacheName())
        assertNotEquals(name, offer.copy(apkAssetId = 6543).cacheName())
        assertNotEquals(name, offer.copy(apkSha256 = "0".repeat(64)).cacheName())
        assertFalse('/' in name)
        assertFalse("github" in name)
        assertTrue(offer.copy(versionName = "../".repeat(500)).cacheName().length < 255)
    }

    @Test fun cleanupUnderstandsVersionedCacheAndDropsLegacyAndUnfinishedFiles() {
        assertEquals(SemVer.parse("1.11.0-rc.2"), cachedVersion(offer.cacheName()))
        assertEquals(SemVer.parse("2.1.3"), cachedVersion(offer.copy(versionName = "2.1.3").cacheName()))
        assertNull(cachedVersion("listen-1.11.0.apk"))
        assertNull(cachedVersion(offer.cacheName() + ".part"))
    }

    @Test fun reuseChecksAllBytesNotJustTheSize() = runTest {
        val apk = folder.newFile()
        assertFalse(apk.matchesAsset(offer))
        apk.writeBytes(data)
        assertTrue(apk.matchesAsset(offer))
        assertTrue(apk.matchesAsset(offer.copy(apkSizeBytes = 0)))
        assertFalse(apk.matchesAsset(offer.copy(apkSizeBytes = data.size + 1L)))
        val changed = data.copyOf().also { it[it.lastIndex]++ }
        apk.writeBytes(changed)
        assertFalse(apk.matchesAsset(offer))
        assertTrue(apk.matchesAsset(offer.copy(apkSha256 = null)))
        apk.writeBytes(data.copyOf(data.size - 1))
        assertFalse(apk.matchesAsset(offer.copy(apkSha256 = null)))
    }

    @Test fun githubAssetIdentityAndChecksumSurviveParsing() {
        fun parse(digest: String) = ReleaseJson.release(Json.parseToJsonElement(
            """{"tag_name":"v1.11.0","assets":[{"name":"listen.apk","id":4000000000,
               "size":145000,"browser_download_url":"https://example.org/file","digest":$digest}]}"""
        ))!!.assets

        val asset = parse("\"sha256:${sha256.uppercase()}\"").single()
        assertEquals(4_000_000_000L, asset.id)
        assertEquals(sha256, asset.sha256)
        assertNull(parse("null").single().sha256)
        assertTrue(parse("\"sha256:abc\"").isEmpty())
    }
}
