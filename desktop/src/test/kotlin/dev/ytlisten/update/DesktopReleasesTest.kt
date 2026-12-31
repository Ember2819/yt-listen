package dev.ytlisten.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopReleasesTest {
    private val linux = DesktopPlatform.of("Linux", "amd64")
    private val linuxArm = DesktopPlatform.of("Linux", "aarch64")
    private val mac = DesktopPlatform.of("Mac OS X", "aarch64")
    private val windows = DesktopPlatform.of("Windows 11", "amd64")

    private fun asset(name: String) = ReleaseAsset(name, "https://x/$name", 1, null)
    private fun builds(platform: DesktopPlatform, vararg names: String) = desktopBuilds(names.map(::asset), platform).map { it.name }
    private fun release(tag: String, vararg names: String, prerelease: Boolean = false) =
        GitHubRelease(tag, null, "", false, prerelease, 1, "", names.map(::asset))

    @Test fun choosesOnlyBuildsForThisSystem() {
        val names = arrayOf(
            "listen-1.12.0-x86_64.apk", "listen_1.12.0-1_amd64.deb", "listen_1.12.0-1_arm64.deb",
            "listen-1.12.0-1.x86_64.rpm", "Listen-1.12.0.dmg", "Listen-1.12.0.msi", "SHA256SUMS",
            "listen-1.12.0-x86_64.rpm.sha256", "source.tar.gz",
        )
        assertEquals(listOf("listen_1.12.0-1_amd64.deb", "listen-1.12.0-1.x86_64.rpm"), builds(linux, *names))
        assertEquals(listOf("listen_1.12.0-1_arm64.deb"), builds(linuxArm, *names))
        assertEquals(listOf("Listen-1.12.0.dmg"), builds(mac, *names))
        assertEquals(listOf("Listen-1.12.0.msi"), builds(windows, *names))
        assertEquals(emptyList<String>(), builds(DesktopPlatform.of("FreeBSD", "amd64"), *names))
        assertEquals(emptyList<String>(), builds(DesktopPlatform.of("Linux", "riscv64"), *names))
    }

    @Test fun architectureAndArchiveNamesAreRead() {
        assertEquals(emptyList<String>(), builds(linux, "listen-i686.rpm", "listen-armv7.deb", "listen-x86.deb"))
        assertEquals(listOf("listen-macos-arm64.dmg"), builds(mac, "listen-macos-arm64.dmg", "listen-macos-x64.dmg", "listen.dmg"))
        assertEquals(listOf("listen-universal.dmg"), builds(mac, "listen-universal.dmg"))
        assertEquals(listOf("listen-darwin-arm64.zip"), builds(mac, "listen-darwin-arm64.zip"))
        assertEquals(emptyList<String>(), builds(windows, "listen-darwin-x64.zip", "listen-x64.zip"))
        assertEquals(listOf("listen-win64.zip"), builds(windows, "listen-win64.zip"))
    }

    @Test fun prefersTheNewestReleaseWithADesktopBuild() {
        val desktop = release("v1.12.0", "listen_1.12.0_amd64.deb")
        val phone = release("v1.13.0", "listen-1.13.0-x86_64.apk")
        val beta = release("v1.14.0", "listen_1.14.0_amd64.deb", prerelease = true)
        assertEquals(desktop, newestDesktopRelease(listOf(phone, beta, desktop), false, linux))
        assertEquals(beta, newestDesktopRelease(listOf(phone, beta, desktop), true, linux))
        assertEquals(phone, newestDesktopRelease(listOf(phone, beta, desktop), false, mac))
    }

    @Test fun releasePagesStayOnTheRepositoryTheListenerChose() {
        assertEquals("https://github.com/owner/repo/releases/tag/v1.2.0", releasePage("owner/repo", "v1.2.0"))
        val odd = releasePage("owner/repo", "v1.2-x/../../../../evil?a#b")!!
        assertTrue(odd, odd.startsWith("https://github.com/owner/repo/releases/tag/v1.2-x%2F"))
        assertNull(releasePage("not a repo", "v1.2.0"))
        assertNull(releasePage("owner/repo", ""))
        listOf(
            "http://github.com/o/r/releases/tag/v1", "https://github.com.evil.example/o/r/releases/tag/v1",
            "https://user@github.com/o/r/releases/tag/v1", "https://github.com:8443/o/r/releases/tag/v1",
            "https://github.com/o/r/releases/download/v1/x.exe", "https://github.com/o/r/releases/tag/v1?x=1",
            "file:///tmp/x", "--help", "",
        ).forEach { assertFalse(it, isReleasePage(it)) }
    }
}
