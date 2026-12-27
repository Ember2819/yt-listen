package dev.ytlisten.update

import dev.ytlisten.extract.arr
import dev.ytlisten.extract.bool
import dev.ytlisten.extract.long
import dev.ytlisten.extract.obj
import dev.ytlisten.extract.str
import kotlinx.serialization.json.JsonElement
import java.time.Instant

/**
 * Pure (Android-free) pieces of the updater so they can be unit tested: repo parsing, version
 * comparison, GitHub release JSON and APK asset selection.
 */

/** Normalises "owner/repo", "github.com/owner/repo" or "https://github.com/owner/repo(.git)(/...)" to "owner/repo". */
fun parseGitHubRepo(input: String): String? {
    var s = input.trim()
    if (s.isEmpty() || s.any { it.isWhitespace() }) return null
    s = s.removePrefix("git+")
    val lower = s.lowercase()
    val hostIndex = listOf("://github.com/", "://www.github.com/").firstNotNullOfOrNull { h ->
        lower.indexOf(h).takeIf { it >= 0 }?.let { it + h.length }
    }
    s = when {
        hostIndex != null -> s.substring(hostIndex)
        lower.startsWith("github.com/") -> s.substring("github.com/".length)
        lower.startsWith("www.github.com/") -> s.substring("www.github.com/".length)
        lower.startsWith("git@github.com:") -> s.substring("git@github.com:".length)
        "://" in s || lower.startsWith("www.") -> return null // some other host
        else -> s
    }
    s = s.substringBefore('?').substringBefore('#')
    val parts = s.split('/').filter { it.isNotEmpty() }
    if (parts.size < 2) return null
    // "owner/repo" alone may not have extra segments; URLs may (".../releases/latest").
    if (hostIndex == null && !lower.contains("github.com") && parts.size != 2) return null
    val owner = parts[0]
    val repo = parts[1].removeSuffix(".git")
    val ownerOk = owner.length <= 39 && owner.matches(Regex("[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?"))
    val repoOk = repo.length in 1..100 && repo.matches(Regex("[A-Za-z0-9._-]+")) && repo != "." && repo != ".."
    return if (ownerOk && repoOk) "$owner/$repo" else null
}

/**
 * Semantic version with lenient parsing: "v1.2", "1.2.3-beta.2+5" and "1.2.3.4" all work.
 * Ordering follows semver precedence (pre-releases sort before the release; build metadata is ignored).
 */
class SemVer private constructor(private val core: List<Long>, private val pre: List<String>) : Comparable<SemVer> {
    val isPrerelease: Boolean get() = pre.isNotEmpty()

    override fun compareTo(other: SemVer): Int {
        for (i in 0 until maxOf(core.size, other.core.size)) {
            val c = core.getOrElse(i) { 0 }.compareTo(other.core.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        if (pre.isEmpty() || other.pre.isEmpty()) return other.pre.size.coerceAtMost(1) - pre.size.coerceAtMost(1)
        for (i in 0 until minOf(pre.size, other.pre.size)) {
            val a = pre[i]
            val b = other.pre[i]
            val an = a.toLongOrNull()
            val bn = b.toLongOrNull()
            val c = when {
                an != null && bn != null -> an.compareTo(bn)
                an != null -> -1
                bn != null -> 1
                else -> a.compareTo(b)
            }
            if (c != 0) return c
        }
        return pre.size.compareTo(other.pre.size)
    }

    override fun equals(other: Any?) = other is SemVer && compareTo(other) == 0
    override fun hashCode() = core.dropLastWhile { it == 0L }.hashCode() * 31 +
        pre.map { it.toLongOrNull()?.toString() ?: it }.hashCode()
    override fun toString() = core.joinToString(".") + if (pre.isEmpty()) "" else "-" + pre.joinToString(".")

    companion object {
        /** Only the installed build has Gradle's suffix. A GitHub tag with the same suffix is a pre-release. */
        fun installed(raw: String, buildType: String): SemVer? =
            parse(if (buildType == "debug" || buildType == "probe") raw.trim().removeSuffix("-$buildType") else raw)

        fun parse(raw: String): SemVer? {
            var s = raw.trim()
            if (s.startsWith("v", ignoreCase = true)) s = s.substring(1)
            s = s.substringBefore('+')
            val dash = s.indexOf('-')
            val corePart = if (dash >= 0) s.substring(0, dash) else s
            val prePart = if (dash >= 0) s.substring(dash + 1) else ""
            val core = corePart.split('.').map { it.toLongOrNull() ?: return null }
            if (core.isEmpty() || core.size > 4) return null
            val pre = if (prePart.isEmpty()) emptyList() else prePart.split('.', '-').filter { it.isNotEmpty() }
            if (dash >= 0 && pre.isEmpty()) return null
            return SemVer(core, pre)
        }
    }
}

/** Tag without a leading "v". */
fun versionFromTag(tag: String): String = tag.trim().let { if (it.startsWith("v", true) && it.getOrNull(1)?.isDigit() == true) it.substring(1) else it }

data class ReleaseAsset(
    val name: String,
    val url: String,
    val size: Long,
    val contentType: String?,
    val id: Long? = null,
    val sha256: String? = null,
)

data class GitHubRelease(
    val tag: String,
    val name: String?,
    val body: String,
    val draft: Boolean,
    val prerelease: Boolean,
    val publishedAt: Long,
    val htmlUrl: String,
    val assets: List<ReleaseAsset>,
) {
    val version: SemVer? get() = SemVer.parse(tag)
    val hasApk: Boolean get() = assets.any { it.name.endsWith(".apk", ignoreCase = true) }

    /** A publisher can mark a beta tag as a full release on GitHub. Respect both signals. */
    internal fun isEligible(includePrereleases: Boolean): Boolean {
        val parsed = version ?: return false
        return !draft && (includePrereleases || (!prerelease && !parsed.isPrerelease))
    }
}

object ReleaseJson {
    private val sha256Hex = Regex("[0-9a-f]{64}")

    fun release(e: JsonElement?): GitHubRelease? {
        val o = e.obj() ?: return null
        val tag = o.str("tag_name") ?: return null
        val assets = o["assets"].arr().orEmpty().mapNotNull { a ->
            val ao = a.obj() ?: return@mapNotNull null
            // Older release assets may have no digest. Never ignore an invalid advertised SHA-256.
            val sha256 = ao.str("digest")?.lowercase()?.takeIf { it.startsWith("sha256:") }?.substringAfter(':')
            if (sha256 != null && !sha256Hex.matches(sha256)) return@mapNotNull null
            ReleaseAsset(
                name = ao.str("name") ?: return@mapNotNull null,
                url = ao.str("browser_download_url") ?: return@mapNotNull null,
                size = ao.long("size") ?: 0L,
                contentType = ao.str("content_type"),
                id = ao.long("id"),
                sha256 = sha256,
            )
        }
        return GitHubRelease(
            tag = tag,
            name = o.str("name"),
            body = o.str("body").orEmpty(),
            draft = o.bool("draft") ?: false,
            prerelease = o.bool("prerelease") ?: false,
            publishedAt = (o.str("published_at") ?: o.str("created_at"))
                ?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L,
            htmlUrl = o.str("html_url").orEmpty(),
            assets = assets,
        )
    }

    fun releases(e: JsonElement?): List<GitHubRelease> = e.arr().orEmpty().mapNotNull { release(it) }
}

/** Prefer a release with an APK this device can install, keeping a fallback for check status. */
fun newestAndroidRelease(
    releases: List<GitHubRelease>,
    includePrereleases: Boolean,
    supportedAbis: List<String>,
): GitHubRelease? {
    val android = releases.filter { it.hasApk }
    val compatible = android.filter { pickApk(it.assets, supportedAbis) != null }
    return newestRelease(compatible, includePrereleases)
        ?: newestRelease(android.ifEmpty { releases }, includePrereleases)
}

/**
 * The newest usable release: no drafts, pre-releases only when asked, and only tags that parse as versions.
 */
fun newestRelease(releases: List<GitHubRelease>, includePrereleases: Boolean): GitHubRelease? =
    releases
        .filter { it.isEligible(includePrereleases) }
        .maxWithOrNull(compareBy<GitHubRelease> { it.version!! }.thenBy { it.publishedAt })

/**
 * The APK for this device: the primary ABI first, then any other supported ABI, then a universal
 * APK, then the only APK. APKs for ABIs this device can't run are never picked.
 */
fun pickApk(assets: List<ReleaseAsset>, supportedAbis: List<String>): ReleaseAsset? {
    val apks = assets.filter { it.name.endsWith(".apk", ignoreCase = true) }
    if (apks.isEmpty()) return null
    val knownAbis = listOf("arm64-v8a", "armeabi-v7a", "armeabi", "x86_64", "x86", "mips64", "mips", "riscv64")
    fun abiOf(name: String): String? {
        val n = name.lowercase()
        // Longest first so "x86_64" isn't read as "x86", and "armeabi-v7a" isn't "armeabi".
        return knownAbis.sortedByDescending { it.length }.firstOrNull { n.contains(it) }
            ?: when {
                n.contains("arm64") || n.contains("aarch64") -> "arm64-v8a"
                n.contains("armv7") || n.contains("arm32") -> "armeabi-v7a"
                else -> null
            }
    }
    // Several APKs for one ABI (e.g. "app-x86_64-release.apk" and "app-x86_64-fdroid-release.apk"): prefer the plainest name.
    val plainest = compareBy<ReleaseAsset> { it.name.length }.thenBy { it.name }
    for (abi in supportedAbis) apks.filter { abiOf(it.name) == abi }.minWithOrNull(plainest)?.let { return it }
    apks.filter { it.name.contains("universal", ignoreCase = true) }.minWithOrNull(plainest)?.let { return it }
    val abiless = apks.filter { abiOf(it.name) == null }
    if (abiless.size == 1) return abiless.single()
    return null
}
