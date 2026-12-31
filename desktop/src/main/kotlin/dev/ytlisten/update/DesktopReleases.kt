package dev.ytlisten.update

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal enum class DesktopOs(val label: String, val names: Set<String>, val packages: Set<String>) {
    LINUX("Linux", setOf("linux"), setOf("deb", "rpm", "appimage", "flatpak")),
    MACOS("macOS", setOf("macos", "mac", "osx", "darwin"), setOf("dmg", "pkg")),
    WINDOWS("Windows", setOf("windows", "win", "win64"), setOf("msi", "exe")),
}

internal enum class DesktopArch(val label: String, val names: Set<String>) {
    X64("x64", setOf("x64", "amd64", "win64")),
    ARM64("ARM64", setOf("arm64", "aarch64")),
}

/** Null parts are systems no desktop build exists for. */
internal data class DesktopPlatform(val os: DesktopOs?, val arch: DesktopArch?) {
    val label: String get() = listOfNotNull(os?.label ?: "this system", arch?.label).joinToString(" ")

    companion object {
        fun of(osName: String, osArch: String): DesktopPlatform {
            val os = osName.lowercase()
            return DesktopPlatform(
                os = when {
                    os.startsWith("windows") -> DesktopOs.WINDOWS
                    os.startsWith("mac") || os.startsWith("darwin") -> DesktopOs.MACOS
                    os.startsWith("linux") -> DesktopOs.LINUX
                    else -> null
                },
                arch = when (osArch.lowercase()) {
                    "amd64", "x86_64", "x64" -> DesktopArch.X64
                    "aarch64", "arm64" -> DesktopArch.ARM64
                    else -> null
                },
            )
        }

        fun current() = of(System.getProperty("os.name").orEmpty(), System.getProperty("os.arch").orEmpty())
    }
}

private val archives = setOf("zip", "gz", "tgz", "xz", "zst")
private val otherArchs = setOf("x86", "i386", "i586", "i686", "x32", "win32", "arm", "armhf", "armv7", "armv7l", "arm32", "riscv64", "ppc64le", "s390x")
private val anyArch = setOf("universal", "noarch", "all")

/**
 * Builds in [assets] made for [platform]. Installers name their system by extension; an archive has to name it.
 * jpackage leaves the architecture out of .dmg and .msi names, so an unnamed one only counts when the release
 * has no build that names this machine's.
 */
internal fun desktopBuilds(assets: List<ReleaseAsset>, platform: DesktopPlatform): List<ReleaseAsset> {
    val os = platform.os ?: return emptyList()
    val arch = platform.arch ?: return emptyList()
    val exact = mutableListOf<ReleaseAsset>()
    val unnamed = mutableListOf<ReleaseAsset>()
    for (asset in assets) {
        val name = asset.name.lowercase().replace("x86_64", "x64").replace("x86-64", "x64")
        val words = name.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.toSet()
        val extension = name.substringAfterLast('.', "")
        val fits = when (extension) {
            in os.packages -> true
            in archives -> words.any { it in os.names }
            else -> false
        }
        if (!fits) continue
        val named = DesktopArch.entries.filter { a -> words.any { it in a.names } }
        when {
            arch in named || words.any { it in anyArch } -> exact += asset
            named.isEmpty() && words.none { it in otherArchs } -> unnamed += asset
        }
    }
    return exact.ifEmpty { unnamed }
}

/** Prefer a release with a build for this computer, keeping a fallback for check status. */
internal fun newestDesktopRelease(
    releases: List<GitHubRelease>,
    includePrereleases: Boolean,
    platform: DesktopPlatform,
): GitHubRelease? =
    newestRelease(releases.filter { desktopBuilds(it.assets, platform).isNotEmpty() }, includePrereleases)
        ?: newestRelease(releases, includePrereleases)

/** Built from the configured repository and the tag, never from a link in the response. */
internal fun releasePage(repo: String, tag: String): String? {
    val (owner, name) = parseGitHubRepo(repo)?.split('/') ?: return null
    val url = HttpUrl.Builder().scheme("https").host("github.com")
        .addPathSegment(owner).addPathSegment(name)
        .addPathSegment("releases").addPathSegment("tag").addPathSegment(tag)
        .build()
    return url.toString().takeIf(::isReleasePage)
}

/** The only kind of link the updater hands to the system. */
internal fun isReleasePage(link: String): Boolean {
    val url = link.toHttpUrlOrNull() ?: return false
    val path = url.pathSegments
    return url.toString() == link && url.scheme == "https" && url.host == "github.com" && url.port == 443 &&
        url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null &&
        path.size == 5 && path[2] == "releases" && path[3] == "tag" && path[4].isNotBlank() &&
        parseGitHubRepo("${path[0]}/${path[1]}") != null
}
