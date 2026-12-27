package dev.ytlisten.update

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleasesTest {
    @Test fun parsesRepos() {
        listOf(
            "owner/repo",
            " owner/repo ",
            "https://github.com/owner/repo",
            "https://github.com/owner/repo.git",
            "https://github.com/owner/repo/",
            "https://github.com/owner/repo/releases/latest",
            "http://www.github.com/owner/repo?tab=readme",
            "github.com/owner/repo",
            "www.github.com/owner/repo/tree/main",
            "git@github.com:owner/repo.git",
        ).forEach { assertEquals(it, "owner/repo", parseGitHubRepo(it)) }
        assertEquals("TeamNewPipe/NewPipe", parseGitHubRepo("https://github.com/TeamNewPipe/NewPipe"))
        assertEquals("a-b/c.d_e", parseGitHubRepo("a-b/c.d_e"))
        listOf(
            "", "owner", "owner/", "/repo", "owner/repo/extra", "https://gitlab.com/owner/repo",
            "owner/re po", "-owner/repo", "owner/..", "https://github.com/owner",
        ).forEach { assertNull(it, parseGitHubRepo(it)) }
    }

    private fun v(s: String) = SemVer.parse(s)!!

    @Test fun comparesVersions() {
        assertTrue(v("1.0.1") > v("1.0.0"))
        assertTrue(v("v1.10.0") > v("1.9.9"))
        assertTrue(v("2.0") > v("1.99.99"))
        assertEquals(v("1.0"), v("1.0.0"))
        assertTrue(v("1.0.0") > v("1.0.0-rc.1"))
        assertTrue(v("1.0.0-rc.2") > v("1.0.0-rc.1"))
        assertTrue(v("1.0.0-rc.10") > v("1.0.0-rc.2"))
        assertTrue(v("1.0.0-beta") > v("1.0.0-alpha.5"))
        assertTrue(v("1.0.0-alpha.1") > v("1.0.0-alpha"))
        assertTrue(v("1.0.0-alpha.beta") > v("1.0.0-alpha.1"))
        assertEquals(v("1.2.3+build.5"), v("1.2.3"))
        assertEquals(v("1.2-rc.01"), v("1.2.0-rc.1"))
        assertEquals(v("1.2-rc.01").hashCode(), v("1.2.0-rc.1").hashCode())
        assertNull(SemVer.parse("nightly"))
        assertNull(SemVer.parse("1.x"))
        assertNull(SemVer.parse("1.0-"))
        assertEquals("0.27.1", versionFromTag("v0.27.1"))
        assertEquals("1.0", versionFromTag("1.0"))
    }

    private fun asset(name: String) = ReleaseAsset(name, "https://x/$name", 1, null)

    @Test fun onlyTheInstalledBuildStripsItsKnownSuffix() {
        for (type in listOf("debug", "probe")) {
            assertEquals(v("1.0.0"), SemVer.installed("1.0.0-$type", type))
            assertEquals(v("1.0.0-rc.1"), SemVer.installed("1.0.0-rc.1-$type", type))
            assertEquals(v("1.0.0-$type"), SemVer.installed("1.0.0-$type", "release"))
            assertTrue(v("1.0.0-$type").isPrerelease)
            assertTrue(v("1.0.0-$type") < v("1.0.0"))
        }
    }

    @Test fun latestFullReleaseMustHaveAStableTagEvenIfItsApkMatches() {
        val stable = GitHubRelease("v1.11.0", null, "", false, false, 1, "", listOf(asset("listen-arm64-v8a.apk")))
        assertTrue(stable.isEligible(includePrereleases = false))
        val previews = listOf("rc.1", "debug", "probe").map { stable.copy(tag = "v1.12.0-$it") }
        for (release in previews + stable.copy(prerelease = true)) {
            assertFalse(release.isEligible(includePrereleases = false))
            assertTrue(release.isEligible(includePrereleases = true))
            assertEquals(stable, newestAndroidRelease(listOf(stable, release), false, listOf("arm64-v8a")))
        }
        for (release in listOf(stable.copy(tag = "nightly"), stable.copy(draft = true))) {
            assertFalse(release.isEligible(includePrereleases = false))
            assertFalse(release.isEligible(includePrereleases = true))
        }
    }

    @Test fun picksApkForAbi() {
        val all = listOf(
            asset("listen-1.1.0-armeabi-v7a.apk"), asset("listen-1.1.0-arm64-v8a.apk"),
            asset("listen-1.1.0-x86_64.apk"), asset("listen-1.1.0-x86.apk"), asset("checksums.txt"),
        )
        assertEquals("listen-1.1.0-arm64-v8a.apk", pickApk(all, listOf("arm64-v8a", "armeabi-v7a", "armeabi"))?.name)
        assertEquals("listen-1.1.0-x86_64.apk", pickApk(all, listOf("x86_64", "arm64-v8a"))?.name)
        assertEquals("listen-1.1.0-x86.apk", pickApk(all, listOf("x86"))?.name)
        assertEquals("listen-1.1.0-armeabi-v7a.apk", pickApk(all.filterNot { "arm64" in it.name }, listOf("arm64-v8a", "armeabi-v7a"))?.name)
        val flavours = listOf(asset("app-x86_64-fdroid-release.apk"), asset("app-x86_64-release.apk"), asset("app-arm64-v8a-release.apk"))
        assertEquals("app-x86_64-release.apk", pickApk(flavours, listOf("x86_64", "arm64-v8a"))?.name)
        val withUniversal = listOf(asset("app-x86_64.apk"), asset("app-universal.apk"))
        assertEquals("app-universal.apk", pickApk(withUniversal, listOf("arm64-v8a"))?.name)
        assertEquals("NewPipe_v0.27.1.apk", pickApk(listOf(asset("NewPipe_v0.27.1.apk")), listOf("x86_64"))?.name)
        assertNull(pickApk(listOf(asset("app-arm64-v8a.apk")), listOf("x86_64")))
        assertNull(pickApk(listOf(asset("source.zip")), listOf("x86_64")))
    }

    @Test fun parsesReleaseJson() {
        val json = Json.parseToJsonElement(
            """[
              {"tag_name":"v1.2.0","name":"1.2","body":"notes","draft":false,"prerelease":false,
               "published_at":"2026-01-02T03:04:05Z","html_url":"https://github.com/o/r/releases/tag/v1.2.0",
               "assets":[{"name":"listen-1.2.0-x86_64.apk","browser_download_url":"https://x/a.apk","size":123,"content_type":"application/vnd.android.package-archive"}]},
              {"tag_name":"v1.3.0-beta.1","draft":false,"prerelease":true,"assets":[]},
              {"tag_name":"v9.0.0","draft":true,"prerelease":false,"assets":[]},
              {"tag_name":"nightly","draft":false,"prerelease":false,"assets":[]}
            ]""",
        )
        val releases = ReleaseJson.releases(json)
        assertEquals(4, releases.size)
        assertEquals(123L, releases[0].assets.single().size)
        assertEquals(1767323045000L, releases[0].publishedAt)
        assertEquals("v1.2.0", newestRelease(releases, includePrereleases = false)?.tag)
        assertEquals("v1.3.0-beta.1", newestRelease(releases, includePrereleases = true)?.tag)
    }

    @Test fun skipsOtherPlatformsReleases() {
        fun release(tag: String, file: String) = GitHubRelease(tag, null, "", false, false, 0, "", listOf(asset(file)))
        val android = release("v1.9.0", "listen-1.9.0-arm64-v8a.apk")
        val ios = release("v2.0.0", "listen.ipa")
        assertEquals(android, newestAndroidRelease(listOf(ios, android), false, listOf("arm64-v8a")))
        assertEquals(ios, newestAndroidRelease(listOf(ios), false, listOf("arm64-v8a")))
        assertEquals(android, newestAndroidRelease(listOf(ios, android), false, listOf("x86_64")))
    }

    @Test fun selectsNewestReleaseWithCompatibleApk() {
        fun release(tag: String, abi: String, draft: Boolean = false) =
            GitHubRelease(tag, null, "", draft, false, 0, "", listOf(asset("listen-$tag-$abi.apk")))

        val releases = listOf(
            release("v2.5.0", "arm64-v8a", draft = true),
            release("v2.4.0", "x86_64"),
            release("v2.3.0-beta.1", "arm64-v8a"),
            release("v2.1.0", "arm64-v8a"),
            release("v2.2.0", "arm64-v8a"),
        )
        val abis = listOf("arm64-v8a")
        val stable = newestAndroidRelease(releases, includePrereleases = false, supportedAbis = abis)
        val preview = newestAndroidRelease(releases, includePrereleases = true, supportedAbis = abis)
        assertEquals("listen-v2.2.0-arm64-v8a.apk", stable?.let { pickApk(it.assets, abis)?.name })
        assertEquals("listen-v2.3.0-beta.1-arm64-v8a.apk", preview?.let { pickApk(it.assets, abis)?.name })
    }
}
